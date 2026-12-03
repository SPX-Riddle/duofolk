package com.duofolk.user;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.redis.TaskLeases;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.account.AccountProfileCache;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.account.VersionedCache;
import com.duofolk.user.auth.AuthenticationRecovery;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.events.AccountEventPublisher;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.friend.FriendDirectory;
import com.duofolk.user.friend.FriendMaintenance;
import com.duofolk.user.search.SearchIndex;
import com.duofolk.user.search.SearchSynchronizer;
import com.duofolk.user.search.UserSearch;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The user service's scheduled tasks on replicas sharing one MySQL and one Valkey (09 section 5.7). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BackgroundTasksIT {
    MySQLContainer<?> mysql;
    GenericContainer<?> valkey;
    TestRedis redis;
    ScriptedRedis scripts;
    JdbcTemplate jdbc;
    UserTestSupport db;
    DataSourceTransactionManager manager;
    AccessCounter counter;
    static final Duration LEASE = Duration.ofMillis(500);
    final AtomicLong ids = new AtomicLong(1_000_000);
    /** Every document the replicas' search writes, by user, counted. */
    final Map<String, AtomicInteger> indexed = new ConcurrentHashMap<>();

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql().withDatabaseName("background");
        valkey = IntegrationContainers.valkey();
        mysql.start();
        valkey.start();
        TestSchema.apply(mysql, "user");
        var source = new SingleConnectionDataSource(
                mysql.getJdbcUrl() + "?useLocalSessionState=true", mysql.getUsername(), mysql.getPassword(), true);
        jdbc = new JdbcTemplate(source);
        db = new UserTestSupport(jdbc);
        manager = new DataSourceTransactionManager(source);
        redis = TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379));
        scripts = new ScriptedRedis(redis.template(), RedisSessionStore::unavailable);
        counter = new AccessCounter().count(mysql).count(redis);
    }

    @AfterAll
    void close() {
        if (counter != null) {
            counter.close();
        }
        if (redis != null) {
            redis.close();
        }
        if (valkey != null) {
            valkey.stop();
        }
        if (mysql != null) {
            mysql.stop();
        }
    }

    @BeforeEach
    void reset() {
        redis.template().execute((RedisCallback<Object>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
        indexed.clear();
    }

    /** Search indices in memory, shared by the replicas. */
    class Indices extends SearchIndex {
        final Set<String> created = ConcurrentHashMap.newKeySet();

        Indices() {
            super(null, "it-");
        }

        @Override
        public boolean exists(String index) {
            return created.contains(index);
        }

        @Override
        public void create(String index) {
            created.add(index);
        }

        @Override
        public void writeAll(List<Write> writes) {
            for (var write : writes) {
                indexed.computeIfAbsent(write.index() + ":" + write.id(), ignored -> new AtomicInteger())
                        .incrementAndGet();
            }
        }

        @Override
        public void refresh(String index) {}
    }

    /** One replica's scheduled tasks on the shared database and Valkey. */
    final class Replica {
        final TaskLeases leases = new TaskLeases(redis.template(), LEASE);
        final UserEvents events;
        final AccountEventPublisher publisher;
        final AuthenticationRecovery recovery;
        final FriendMaintenance friends;
        final SearchSynchronizer search;

        Replica(Indices indices) {
            events = new UserEvents(db.tasks(manager, JacksonDefaults.mapper()), 0, "user-events");
            var versioned = new VersionedCache(scripts);
            var directory = new UserDirectory(
                    db.users,
                    db.humans,
                    "https://example.org",
                    "",
                    new AccountProfileCache(versioned, db.users),
                    versioned);
            var access = new AccountAccess(db.users);
            var rates = TestRateLimits.of(scripts);
            publisher = new AccountEventPublisher(events, null, new SimpleMeterRegistry(), 0);
            recovery = new AuthenticationRecovery(
                    db.authenticationMutations(
                            manager, db.accounts(), new RedisSessionStore(scripts, Duration.ofDays(30))),
                    leases);
            friends = new FriendMaintenance(
                    db.friendService(
                            manager,
                            access,
                            directory,
                            events,
                            ids::incrementAndGet,
                            rates,
                            new FriendDirectory(db.users, db.friends, scripts)),
                    leases);
            search = new SearchSynchronizer(
                    db.userSearch(manager, indices, directory, rates), new SimpleMeterRegistry(), leases);
        }
    }

    void report(String operation, AccessCounter.Counts used) {
        System.out.printf(
                "ACCESS %s 1: MySQL %d, Valkey %d, HTTP %d%n", operation, used.mysql(), used.valkey(), used.http());
    }

    static void together(AccessCounter.Action first, AccessCounter.Action second) {
        CompletableFuture.allOf(
                        CompletableFuture.runAsync(unchecked(first)), CompletableFuture.runAsync(unchecked(second)))
                .join();
    }

    static Runnable unchecked(AccessCounter.Action action) {
        return () -> {
            try {
                action.run();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        };
    }

    void user(long id, String nickname) {
        jdbc.update(
                "INSERT INTO `user`(id,type,status,nickname,created_at,updated_at)"
                        + " VALUES (?,'human','active',?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                id,
                nickname);
    }

    @Test
    void oneReplicaSynchronizesTheSearchAndTheOtherTakesOver() throws Exception {
        jdbc.update("DELETE FROM `user`");
        jdbc.update("UPDATE user_search_state SET ready = FALSE, scan_id = 0, index_name = ''");
        for (long id = 1; id <= 3; id++) {
            user(id, "person " + id);
        }
        var shared = new Indices();
        var a = new Replica(shared);
        var b = new Replica(shared);
        for (int round = 0; round < 3; round++) {
            together(a.search::synchronize, b.search::synchronize);
        }
        assertEquals(6, indexed.size(), "both indices hold the three people");
        indexed.forEach((document, writes) -> assertEquals(1, writes.get(), document));

        // The holder stops without handing over; once its lease lapses the other replica indexes a change.
        var holder = a.leases.hold(UserSchedules.SEARCH_LEASE) ? a : b;
        var other = holder == a ? b : a;
        jdbc.update("UPDATE `user` SET nickname = 'renamed', profile_version = profile_version + 1 WHERE id = 2");
        new TransactionTemplate(manager)
                .executeWithoutResult(
                        status -> other.events.emit("ProfileUpdated", "user", 2, 2, Map.of("userId", "2")));
        other.search.synchronize();
        assertEquals(1, indexed.get(UserSearch.ADMIN_INDEX + ":2").get(), "the holder's lease is still running");
        Thread.sleep(LEASE.toMillis() + 200);
        other.search.synchronize();
        assertEquals(2, indexed.get(UserSearch.ADMIN_INDEX + ":2").get());
        assertEquals(1, indexed.get(UserSearch.ADMIN_INDEX + ":1").get());
    }

    /**
     * Elasticsearch answering after 5 seconds must not hold the search state row: the synchronization and an MQ
     * event each change it with single statements outside any transaction. Another connection locks the row over
     * and over meanwhile and never waits longer than a database round trip.
     */
    @Test
    void aSlowIndexNeverHoldsTheSearchStateRow() throws Exception {
        jdbc.update("DELETE FROM `user`");
        jdbc.update("UPDATE user_search_state SET ready = FALSE, scan_id = 0, index_name = ''");
        for (long id = 1; id <= 3; id++) {
            user(id, "person " + id);
        }
        var slowExists = new AtomicBoolean(true);
        var slowPut = new AtomicBoolean(true);
        var slow = new Indices() {
            @Override
            public boolean exists(String index) {
                pause(slowExists);
                return super.exists(index);
            }

            @Override
            public void writeAll(List<Write> writes) {
                pause(slowPut);
                super.writeAll(writes);
            }
        };
        var replica = new Replica(slow);
        var probe = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        var locking = new TransactionTemplate(new DataSourceTransactionManager(probe));
        var probeJdbc = new JdbcTemplate(probe);
        long longest = 0;
        int probes = 0;
        var started = System.nanoTime();
        var run = CompletableFuture.runAsync(unchecked(() -> {
            replica.search.synchronize();
            // Ready now: an event received meanwhile is indexed with the same slow writes.
            slowPut.set(true);
            var event = new TransactionTemplate(manager)
                    .execute(status -> replica.events.emit("ProfileUpdated", "user", 2, 2, Map.of("userId", "2")));
            assertTrue(db.userSearch(manager, slow, null, null).consume(event));
        }));
        while (!run.isDone()) {
            long before = System.nanoTime();
            locking.executeWithoutResult(status -> probeJdbc.queryForList(
                    "SELECT singleton_id FROM user_search_state WHERE singleton_id = 1 FOR UPDATE"));
            longest = Math.max(longest, System.nanoTime() - before);
            probes++;
            Thread.sleep(50);
        }
        run.join();
        long seconds = Duration.ofNanos(System.nanoTime() - started).toSeconds();
        System.out.printf(
                "LOCK user_search_state: %d probes during %d s of slow index calls, longest wait %d ms%n",
                probes, seconds, Duration.ofNanos(longest).toMillis());
        assertTrue(seconds >= 10, "the index calls were slow");
        assertTrue(Duration.ofNanos(longest).toMillis() < 500, "longest wait for the row: " + longest);
    }

    static void pause(AtomicBoolean once) {
        if (once.getAndSet(false)) {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void oneReplicaRunsTheRecoveryAndTheMaintenanceAndTheOtherTakesOver() throws Exception {
        var shared = new Indices();
        var a = new Replica(shared);
        var b = new Replica(shared);
        a.recovery.recover();
        a.friends.clean();
        var alone = counter.during(() -> {
            a.recovery.recover();
            a.friends.clean();
        });
        var both = counter.during(() -> together(
                () -> {
                    a.recovery.recover();
                    a.friends.clean();
                },
                () -> {
                    b.recovery.recover();
                    b.friends.clean();
                }));
        assertEquals(alone.mysql(), both.mysql(), "the other replica runs no statement");
        Thread.sleep(LEASE.toMillis() + 200);
        var takenOver = counter.during(() -> {
            b.recovery.recover();
            b.friends.clean();
        });
        assertEquals(alone.mysql(), takenOver.mysql(), "the other replica runs them once the lease lapsed");
    }

    @Test
    void idleRuns() throws Exception {
        var a = new Replica(new Indices());
        var b = new Replica(new Indices());
        a.publisher.publish();
        a.recovery.recover();
        a.friends.clean();
        a.search.synchronize();
        report("idle account event publisher", counter.during(a.publisher::publish));
        report("idle authentication recovery, lease holder", counter.during(a.recovery::recover));
        report("idle authentication recovery, other replica", counter.during(b.recovery::recover));
        report("idle friend maintenance, lease holder", counter.during(a.friends::clean));
        report("idle friend maintenance, other replica", counter.during(b.friends::clean));
        report("idle user search synchronization, lease holder", counter.during(a.search::synchronize));
        report("idle user search synchronization, other replica", counter.during(b.search::synchronize));
    }
}
