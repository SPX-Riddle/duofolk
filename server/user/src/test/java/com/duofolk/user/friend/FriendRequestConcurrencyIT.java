package com.duofolk.user.friend;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.user.TestRateLimits;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.events.UserEvents;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Friend requests sent at the same moment on a pool of connections: by many pairs of users at once, and by both
 * users of one pair to each other. None may deadlock; each pair ends as friends with one accepted request.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FriendRequestConcurrencyIT {
    private MySQLContainer<?> mysql;
    private GenericContainer<?> valkey;
    private TestRedis redis;
    private HikariDataSource source;
    private JdbcTemplate jdbc;
    private UserTestSupport db;
    private DataSourceTransactionManager manager;
    private FriendService friends;
    private final AtomicLong ids = new AtomicLong(4_000_000);

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql().withDatabaseName("friend_races");
        valkey = IntegrationContainers.valkey();
        mysql.start();
        valkey.start();
        TestSchema.apply(mysql, "user");
        source = new HikariDataSource();
        source.setJdbcUrl(mysql.getJdbcUrl() + "?useLocalSessionState=true");
        source.setUsername(mysql.getUsername());
        source.setPassword(mysql.getPassword());
        source.setMaximumPoolSize(45);
        jdbc = new JdbcTemplate(source);
        db = new UserTestSupport(jdbc);
        manager = new DataSourceTransactionManager(source);
        redis = TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379));
        var scripts = new ScriptedRedis(redis.template(), RedisSessionStore::unavailable);
        friends = db.friendService(
                manager,
                new AccountAccess(db.users),
                new UserDirectory(db.users, db.humans, "https://example.org"),
                new UserEvents(db.tasks(manager, JacksonDefaults.mapper()), 0, "user-events"),
                ids::incrementAndGet,
                TestRateLimits.of(scripts),
                new FriendDirectory(db.users, db.friends, scripts));
    }

    @AfterAll
    void close() {
        if (source != null) {
            source.close();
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

    private long person() {
        long id = ids.incrementAndGet();
        var account = new UserAccount(
                id, "racer" + id + "@example.org", "test", "Racer " + id, "", "en", AccountStatus.ACTIVE, 1);
        new TransactionTemplate(manager).executeWithoutResult(s -> db.accounts().insert(account));
        return id;
    }

    /** Runs every call at once and returns the failures; the calls themselves are allowed to answer anything. */
    private List<Throwable> together(List<Callable<Object>> calls) throws Exception {
        var go = new CountDownLatch(1);
        var failures = new ArrayList<Throwable>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = calls.stream()
                    .map(call -> pool.submit(() -> {
                        go.await();
                        return call.call();
                    }))
                    .toList();
            go.countDown();
            for (var future : futures) {
                try {
                    future.get(30, TimeUnit.SECONDS);
                } catch (java.util.concurrent.ExecutionException failure) {
                    failures.add(failure.getCause());
                }
            }
        }
        return failures;
    }

    private long accepted(long a, long b) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM friend_request WHERE status='accepted' AND ((from_id=? AND to_id=?) OR "
                        + "(from_id=? AND to_id=?))",
                Long.class,
                a,
                b,
                b,
                a);
    }

    private long friendRows(long a, long b) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM friend WHERE (user_id=? AND friend_id=?) OR (user_id=? AND friend_id=?)",
                Long.class,
                a,
                b,
                b,
                a);
    }

    /** Twenty pairs of users, the two users of each pair requesting each other, all at the same moment. */
    @Test
    void manyPairsRequestingEachOtherAtOnceNeitherDeadlockNorLoseARequest() throws Exception {
        for (int round = 0; round < 3; round++) {
            var pairs = new ArrayList<long[]>();
            var calls = new ArrayList<Callable<Object>>();
            for (int i = 0; i < 20; i++) {
                long a = person();
                long b = person();
                pairs.add(new long[] {a, b});
                calls.add(() -> friends.request(a, b, "Hello", null));
                calls.add(() -> friends.request(b, a, "Hello", null));
            }
            var failures = together(calls);
            assertEquals(List.of(), failures, "round " + round);
            for (var pair : pairs) {
                assertEquals(2, friendRows(pair[0], pair[1]), "both directions, round " + round);
                assertEquals(1, accepted(pair[0], pair[1]), "the second request accepted the first");
            }
        }
    }

    /** One pair whose users request each other from several connections at once. */
    @Test
    void onePairRequestingEachOtherRepeatedlyAtOnceEndsAsFriends() throws Exception {
        long a = person();
        long b = person();
        var calls = new ArrayList<Callable<Object>>();
        for (int i = 0; i < 5; i++) {
            calls.add(() -> friends.request(a, b, "Hello", null));
            calls.add(() -> friends.request(b, a, "Hello", null));
        }
        var failures = together(calls);
        // A repeat may find the request pending or the users already friends; nothing else may fail.
        assertTrue(
                failures.stream()
                        .allMatch(failure -> failure.getMessage() != null
                                && List.of("A request is already pending", "Already friends")
                                        .contains(failure.getMessage())),
                failures.toString());
        assertEquals(2, friendRows(a, b));
        assertEquals(1, accepted(a, b));
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM friend_request WHERE status='pending' AND from_id IN (?, ?)",
                        Long.class,
                        a,
                        b));
    }
}
