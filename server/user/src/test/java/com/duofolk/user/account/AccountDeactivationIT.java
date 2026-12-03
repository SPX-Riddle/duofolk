package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.auth.AuthenticationMutations;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.friend.FriendDirectory;
import com.duofolk.user.friend.mapper.FriendMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Deactivating human accounts: concurrent deactivations of mutual friends, and the statements of one. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccountDeactivationIT {
    private static final String AGENT_USER = "INSERT INTO `user`(id,type,status,nickname,created_at,updated_at) "
            + "VALUES (?,'agent','active','Agent',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))";
    private static final String AGENT = "INSERT INTO agent(id,owner_id,runtime_kind,created_at,updated_at) "
            + "VALUES (?,?,'codex',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))";
    private static final String FRIEND = "INSERT INTO friend(user_id,friend_id,remark,automatic,created_at) "
            + "VALUES (?,?,'',FALSE,UTC_TIMESTAMP(3))";
    private static final String REQUEST = "INSERT INTO friend_request(id,from_id,to_id,status,created_at,updated_at) "
            + "VALUES (?,?,?,'pending',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))";

    private final AtomicLong ids = new AtomicLong(5_000_000);
    private MySQLContainer<?> mysql;
    private HikariDataSource source;
    private GenericContainer<?> valkey;
    private TestRedis redis;
    private JdbcTemplate jdbc;
    private UserTestSupport db;
    private DataSourceTransactionManager manager;
    private UserEvents events;
    private AuthenticationMutations mutations;
    private FriendDirectory directory;
    private AccountLifecycle lifecycle;
    private AccessCounter counter;

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql().withDatabaseName("account_deactivation");
        mysql.start();
        valkey = IntegrationContainers.valkey();
        valkey.start();
        // A pool as in the service, so that the counts include no connection setup.
        source = new HikariDataSource();
        source.setJdbcUrl(
                mysql.getJdbcUrl() + (mysql.getJdbcUrl().contains("?") ? "&" : "?") + "useLocalSessionState=true");
        source.setUsername(mysql.getUsername());
        source.setPassword(mysql.getPassword());
        source.setMaximumPoolSize(30);
        source.setMinimumIdle(30);
        jdbc = new JdbcTemplate(source);
        db = new UserTestSupport(jdbc);
        manager = new DataSourceTransactionManager(source);
        TestSchema.apply(source, "user");
        redis = TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379));
        var scripts = new ScriptedRedis(redis.template(), RedisSessionStore::unavailable);
        events = new UserEvents(
                TestMybatis.reliableTasks(source, new TransactionTemplate(manager), JacksonDefaults.mapper()),
                0,
                "user-events");
        var repository = db.accounts();
        mutations =
                db.authenticationMutations(manager, repository, new RedisSessionStore(scripts, Duration.ofDays(30)));
        directory = new FriendDirectory(db.users, db.friends, scripts);
        lifecycle = lifecycle(db.friends);
        counter = new AccessCounter().count(mysql).count(redis);
        // The pool opens its connections in the background; counts start once it is full.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (source.getHikariPoolMXBean().getTotalConnections() < 30 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
    }

    @AfterAll
    void close() {
        if (counter != null) {
            counter.close();
        }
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

    @Test
    void twentyMutualFriendsDeactivateAtOnceWithoutDeadlock() throws Exception {
        int size = 20;
        long outsider = human();
        var humans = new ArrayList<Long>();
        var agents = new ArrayList<Long>();
        for (int i = 0; i < size; i++) {
            long human = human();
            humans.add(human);
            agents.add(agent(human));
            befriend(human, outsider);
            jdbc.update(REQUEST, ids.incrementAndGet(), i % 2 == 0 ? human : outsider, i % 2 == 0 ? outsider : human);
        }
        for (int i = 0; i < size; i++) {
            for (int j = i + 1; j < size; j++) {
                befriend(humans.get(i), humans.get(j));
            }
        }
        long outsiderVersion = relationVersion(outsider);
        var gate = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<?>>();
            for (long human : humans) {
                futures.add(workers.submit(() -> {
                    gate.await();
                    lifecycle.deactivateHuman(human, "test");
                    return null;
                }));
            }
            gate.countDown();
            for (var future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        }
        String in = String.join(",", humans.stream().map(String::valueOf).toList());
        String agentIn = String.join(",", agents.stream().map(String::valueOf).toList());
        assertEquals(
                size,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM `user` WHERE status='deactivated' AND id IN (" + in + ")",
                        Integer.class));
        assertEquals(
                size,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM agent WHERE status='deactivated' AND id IN (" + agentIn + ")",
                        Integer.class));
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM friend WHERE user_id IN (" + in + ") OR friend_id IN (" + in + ")",
                        Integer.class));
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM friend_request WHERE from_id IN (" + in + ") OR to_id IN (" + in + ")",
                        Integer.class));
        // Each deactivation removes one of the outsider's friendships and raises its relation version once.
        assertEquals(outsiderVersion + size, relationVersion(outsider));
        // The Agents stay friends with nobody but their former owner, which removed that friendship.
        assertEquals(
                0,
                jdbc.queryForObject("SELECT COUNT(*) FROM friend WHERE user_id IN (" + agentIn + ")", Integer.class));
        assertEquals(
                size,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM outbox_event WHERE event_type='UserDeactivated' AND aggregate_id IN ("
                                + in + ")",
                        Integer.class));
    }

    /** The statements of one deactivation, with one friend and with ten; one Agent each time. */
    @Test
    void deactivationStatementsDoNotGrowWithFriends() throws Exception {
        // The first command on a fresh connection carries its setup.
        deactivationCounts(0);
        var few = deactivationCounts(1);
        var many = deactivationCounts(10);
        System.out.println("deactivate human: 1 friend " + few + ", 10 friends " + many);
        // Valkey: fencing the friends' directories is one pipeline with one command per friend.
        assertEquals(few.mysql(), many.mysql());
        assertEquals(few.http(), many.http());
    }

    @Test
    void aFriendAddedBeforeTheLocksRestartsTheDeactivation() {
        long human = human();
        befriend(human, human());
        var reads = new AtomicInteger();
        var added = new ArrayList<Long>();
        lifecycle(addingFriendAfterUnlockedRead(human, 1, reads, added)).deactivateHuman(human, "test");
        assertEquals(2, reads.get());
        assertEquals("deactivated", status(human));
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM friend WHERE user_id=? OR friend_id=?", Integer.class, human, human));
        // The late friend was locked and fenced like the others.
        assertEquals(2, relationVersion(added.getFirst()));
    }

    @Test
    void friendsKeepChangingThenDeactivationFailsAsRetryable() {
        long human = human();
        long friend = human();
        befriend(human, friend);
        var reads = new AtomicInteger();
        var lifecycle = lifecycle(addingFriendAfterUnlockedRead(human, Integer.MAX_VALUE, reads, new ArrayList<>()));
        var failure = assertThrows(ApiException.class, () -> lifecycle.deactivateHuman(human, "test"));
        assertEquals(ErrorCode.UNAVAILABLE, failure.error());
        assertEquals(3, reads.get());
        assertEquals("active", status(human));
        assertEquals(1, relationVersion(friend));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM friend WHERE user_id=?", Integer.class, friend));
    }

    private AccountLifecycle lifecycle(FriendMapper friends) {
        var transactional = TestMybatis.transactional(
                new AccountLifecycleTransactions(db.users, db.agents, db.operations, db.onboarding, events), manager);
        var result = new AccountLifecycle(
                db.users,
                db.humans,
                db.agents,
                db.operations,
                db.onboarding,
                friends,
                db.requests,
                db.avatars,
                transactional,
                events,
                mutations,
                db.accounts(),
                NoOpPasswordEncoder.getInstance());
        result.setFriendDirectory(directory);
        return result;
    }

    /** Befriends the user with a new account after each of the first {@code times} unlocked reads of its friends. */
    private FriendMapper addingFriendAfterUnlockedRead(long user, int times, AtomicInteger reads, List<Long> added) {
        return (FriendMapper) Proxy.newProxyInstance(
                FriendMapper.class.getClassLoader(), new Class<?>[] {FriendMapper.class}, (proxy, method, args) -> {
                    Object result = method.invoke(db.friends, args);
                    if (method.getName().equals("listRowsOf")
                            && !TransactionSynchronizationManager.isActualTransactionActive()
                            && reads.incrementAndGet() <= times) {
                        long friend = human();
                        befriend(user, friend);
                        added.add(friend);
                    }
                    return result;
                });
    }

    private String status(long id) {
        return jdbc.queryForObject("SELECT status FROM `user` WHERE id=?", String.class, id);
    }

    private AccessCounter.Counts deactivationCounts(int friends) throws Exception {
        long human = human();
        agent(human);
        for (int i = 0; i < friends; i++) {
            befriend(human, human());
        }
        return counter.during(() -> lifecycle.deactivateHuman(human, "test"));
    }

    private long human() {
        long id = ids.incrementAndGet();
        var account =
                new UserAccount(id, "user" + id + "@example.org", "test", "User", "", "en", AccountStatus.ACTIVE, 1);
        new TransactionTemplate(manager)
                .executeWithoutResult(status -> db.accounts().insert(account));
        return id;
    }

    /** An Agent owned by the human, friends with it in both directions as onboarding leaves them. */
    private long agent(long owner) {
        long id = ids.incrementAndGet();
        jdbc.update(AGENT_USER, id);
        jdbc.update(AGENT, id, owner);
        befriend(owner, id);
        return id;
    }

    private void befriend(long a, long b) {
        jdbc.update(FRIEND, a, b);
        jdbc.update(FRIEND, b, a);
    }

    private long relationVersion(long id) {
        return jdbc.queryForObject("SELECT relation_version FROM `user` WHERE id=?", Long.class, id);
    }
}
