package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.user.TestRateLimits;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.account.MybatisUserAccountRepository;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserAccountRepository;
import com.duofolk.user.account.UserIdGenerator;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.api.AuthenticationRequest;
import com.duofolk.user.events.UserEvents;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RedisAccountSessionsIT {
    private MySQLContainer<?> mysql;
    private GenericContainer<?> redis;
    private RedisClient inspection;
    private StatefulRedisConnection<String, String> connection;
    private RedisSessionStore store;
    private TestRedis storeConnection;
    private SessionService sessions;
    private JdbcTemplate jdbc;
    private UserTestSupport db;
    private MybatisUserAccountRepository accounts;
    private TransactionTemplate transactions;
    private AccountSessionCoordinator coordinator;
    private AuthenticationMutations mutations;
    private String redisUrl;
    private final AtomicLong ids = new AtomicLong(90000);

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql()
                .withDatabaseName("account_sessions")
                .withUrlParam("connectionTimeZone", "UTC")
                .withUrlParam("forceConnectionTimeZoneToSession", "true");
        redis = IntegrationContainers.valkey();
        mysql.start();
        redis.start();
        var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        TestSchema.apply(source, "user");
        jdbc = new JdbcTemplate(source);
        db = new UserTestSupport(jdbc);
        accounts = db.accounts();
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        redisUrl = "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379);
        storeConnection = TestRedis.connect(redisUrl);
        store = new RedisSessionStore(
                new ScriptedRedis(storeConnection.template(), RedisSessionStore::unavailable), Duration.ofDays(30));
        sessions = new SessionService(store, Duration.ofDays(30));
        coordinator = new AccountSessionCoordinator(
                sessions,
                TestMybatis.transactional(
                        new AccountSessionTransactions(accounts, null, null), transactions.getTransactionManager()));
        mutations = db.authenticationMutations(transactions.getTransactionManager(), accounts, store);
        inspection = RedisClient.create(redisUrl);
        connection = inspection.connect();
    }

    @AfterAll
    void stop() {
        if (connection != null) {
            connection.close();
        }
        if (inspection != null) {
            inspection.shutdown();
        }
        if (store != null) {
            storeConnection.close();
        }
        if (redis != null) {
            redis.stop();
        }
        if (mysql != null) {
            mysql.stop();
        }
    }

    @Test
    void redisIsTheOnlySessionSourceAndMissingKeysNeverResurrect() {
        var account = account();
        var first = coordinator.issue(account);
        String owner = first.userId();
        String digest = RedisSessionStore.digest(first.sessionId());
        var redisCommands = connection.sync();
        assertEquals(owner, RedisSessionStore.owner(first.sessionId()));
        assertFalse(
                redisCommands.hget(RedisSessionStore.key(owner), "s:" + digest).contains(first.sessionId()));
        try (var restartedConnection = TestRedis.connect(redisUrl)) {
            var restarted = new RedisSessionStore(
                    new ScriptedRedis(restartedConnection.template(), RedisSessionStore::unavailable),
                    Duration.ofDays(30));
            assertTrue(restarted.get(first.sessionId()).isPresent());
        }
        redisCommands.hdel(RedisSessionStore.key(owner), "guard");
        assertTrue(sessions.authenticate(first.sessionId(), Instant.now()).isEmpty());
        assertFalse(sessions.renew(first.sessionId(), first.generation(), Instant.now()));
        var second = coordinator.issue(account);
        assertNotEquals(first.generation(), second.generation());
        assertTrue(sessions.authenticate(first.sessionId(), Instant.now()).isEmpty());
        // A session ID moved to another owner prefix finds nothing.
        String foreign = "1" + second.sessionId();
        assertTrue(sessions.authenticate(foreign, Instant.now()).isEmpty());
        assertFalse(sessions.renew(foreign, second.generation(), Instant.now()));
        var active = sessions.authenticateActive(
                        second.sessionId(), Instant.now().plusSeconds(60))
                .orElseThrow();
        assertTrue(active.lastActiveAt().isAfter(second.lastActiveAt()));
        assertTrue(active.expiresAt().isAfter(second.expiresAt()));
        var third = coordinator.issue(account);
        redisCommands.hdel(RedisSessionStore.key(owner), "s:" + RedisSessionStore.digest(third.sessionId()));
        assertTrue(sessions.authenticate(third.sessionId(), Instant.now()).isEmpty());
        assertTrue(sessions.authenticateActive(third.sessionId(), Instant.now()).isEmpty());
        assertFalse(sessions.renew(third.sessionId(), third.generation(), Instant.now()));
        assertTrue(sessions.authenticate(null, Instant.now()).isEmpty());
        assertTrue(sessions.authenticate("not-a-session", Instant.now()).isEmpty());
    }

    @Test
    void logoutIsDeviceScopedAndCannotRaceRenewalIntoRecreation() throws Exception {
        var account = account();
        var first = coordinator.issue(account);
        var second = coordinator.issue(account);
        assertFalse(sessions.renew(first.sessionId(), "wrong-generation", Instant.now()));
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var logout = executor.submit(() -> {
                start.await();
                sessions.revoke(first.sessionId());
                return null;
            });
            var renew = executor.submit(() -> {
                start.await();
                return sessions.renew(first.sessionId(), first.generation(), Instant.now());
            });
            start.countDown();
            logout.get(5, TimeUnit.SECONDS);
            renew.get(5, TimeUnit.SECONDS);
        }
        sessions.revoke(first.sessionId());
        assertTrue(sessions.authenticate(first.sessionId(), Instant.now()).isEmpty());
        assertFalse(sessions.renew(first.sessionId(), first.generation(), Instant.now()));
        assertTrue(sessions.authenticate(second.sessionId(), Instant.now()).isPresent());
    }

    @Test
    void passiveAuthenticationDoesNotRenewButActiveUseDoes() {
        var account = account();
        var old = sessions.create(Long.toString(account.id()), 1, Instant.now().minusSeconds(120));
        var controller =
                new InternalAuthenticationController(new CredentialAuthentication(sessions, db.credentials, null));
        controller.authenticate(new AuthenticationRequest("humanSession", old.sessionId()));
        assertEquals(
                old.lastActiveAt().toEpochMilli(),
                store.get(old.sessionId()).orElseThrow().lastActiveAt().toEpochMilli());
        controller.authenticate(new AuthenticationRequest("humanSession", old.sessionId(), true));
        assertTrue(store.get(old.sessionId())
                .orElseThrow()
                .expiresAt()
                .isAfter(old.expiresAt().plusSeconds(60)));
        connection
                .sync()
                .hpexpireat(
                        RedisSessionStore.key(old.userId()),
                        Instant.now().minusSeconds(1),
                        "s:" + RedisSessionStore.digest(old.sessionId()));
        assertTrue(store.get(old.sessionId()).isEmpty());
        assertFalse(sessions.renew(old.sessionId(), old.generation(), Instant.now()));
    }

    @Test
    void redisFailureDoesNotUndoRegistrationOrBecomeInvalidCredentials() {
        String email = "fault-" + ids.incrementAndGet() + "@example.org";
        var auth = new AuthService(
                accounts,
                new EmailCodeService(new InMemoryEmailCodeStore()),
                NoOpPasswordEncoder.getInstance(),
                sessions,
                new UserIdGenerator(),
                coordinator);
        String code = auth.issueEmailCode(email, "register");
        var docker = DockerClientFactory.instance().client();
        docker.pauseContainerCmd(redis.getContainerId()).exec();
        try {
            assertEquals(
                    ErrorCode.AUTH_SERVICE_UNAVAILABLE,
                    assertThrows(ApiException.class, () -> auth.register(email, code, "password-123", "Fault test"))
                            .error());
            assertTrue(accounts.existsByEmail(email), "The committed account must survive Redis failure");
        } finally {
            docker.unpauseContainerCmd(redis.getContainerId()).exec();
        }
        var login = auth.login(email, "password-123");
        assertEquals(
                login.account().id(),
                auth.requireSession(login.session().sessionId()).id());
    }

    @Test
    void committedRevocationRecoversAndOldRetriesCannotRevokeNewLogins() {
        var account = account();
        var old = coordinator.issue(account);
        String operation = "revoke-" + account.id();
        mutations.prepare(account.id(), operation, null);
        mutations.commit(account.id(), operation);
        assertEquals(
                ErrorCode.AUTH_SERVICE_UNAVAILABLE,
                assertThrows(ApiException.class, () -> sessions.authenticate(old.sessionId(), Instant.now()))
                        .error());
        assertThrows(ApiException.class, () -> coordinator.issue(account));
        try (var restartedConnection = TestRedis.connect(redisUrl)) {
            var restarted = new RedisSessionStore(
                    new ScriptedRedis(restartedConnection.template(), RedisSessionStore::unavailable),
                    Duration.ofDays(30));
            db.authenticationMutations(transactions.getTransactionManager(), accounts, restarted)
                    .recover(Instant.now());
        }
        assertTrue(sessions.authenticate(old.sessionId(), Instant.now()).isEmpty());
        var fresh = coordinator.issue(accounts.findById(account.id()).orElseThrow());
        mutations.revoke(account.id(), operation, null);
        assertTrue(sessions.authenticate(fresh.sessionId(), Instant.now()).isPresent());
        assertEquals(2, fresh.authorizationVersion());
        assertEquals("completed", state(operation));
    }

    @Test
    void redisCompletionWithLostDatabaseAcknowledgementIsIdempotent() {
        var account = account();
        var kept = coordinator.issue(account);
        String operation = "lost-ack-" + account.id();
        mutations.prepare(account.id(), operation, kept.sessionId());
        mutations.commit(account.id(), operation);
        String next = jdbc.queryForObject(
                "SELECT next_guard FROM auth_mutation WHERE mutation_id=?", String.class, operation);
        assertTrue(store.finish(
                kept.userId(), operation, kept.generation(), next, 2, RedisSessionStore.digest(kept.sessionId())));
        assertEquals("committed", state(operation));
        assertThrows(ApiException.class, () -> coordinator.issue(account));
        mutations.recover(Instant.now());
        var fresh = coordinator.issue(accounts.findById(account.id()).orElseThrow());
        assertTrue(store.finish(
                kept.userId(), operation, kept.generation(), next, 2, RedisSessionStore.digest(kept.sessionId())));
        assertTrue(store.get(fresh.sessionId()).isPresent());
        assertTrue(store.get(kept.sessionId()).isPresent());
    }

    @Test
    void abandonedGuardRollsBackAndLateBlockCommandsAreFenced() {
        var account = account();
        var original = coordinator.issue(account);
        String operation = "abandon-" + account.id();
        mutations.prepare(account.id(), operation, null);
        assertTrue(store.block(original.userId(), operation, original.generation()));
        assertThrows(ApiException.class, () -> coordinator.issue(account));
        mutations.recover(Instant.now().plusSeconds(31));
        assertEquals("aborted", state(operation));
        assertEquals(1, accounts.findById(account.id()).orElseThrow().authVersion());
        assertTrue(sessions.authenticate(original.sessionId(), Instant.now()).isPresent());
        assertFalse(
                store.block(original.userId(), operation, original.generation()),
                "A timed-out old command must stay aborted");
        assertTrue(sessions.authenticate(original.sessionId(), Instant.now()).isPresent());
    }

    @Test
    void keepCurrentSessionChangesItsVersionWithoutExtendingItsLifetime() {
        var account = account();
        var kept = coordinator.issue(account);
        var other = coordinator.issue(account);
        mutations.revoke(account.id(), "keep-" + account.id(), kept.sessionId());
        var current = sessions.authenticate(kept.sessionId(), Instant.now()).orElseThrow();
        assertEquals(2, current.authorizationVersion());
        assertNotEquals(kept.generation(), current.generation());
        assertEquals(kept.expiresAt().toEpochMilli(), current.expiresAt().toEpochMilli());
        assertTrue(sessions.authenticate(other.sessionId(), Instant.now()).isEmpty());
        assertFalse(sessions.renew(kept.sessionId(), kept.generation(), Instant.now()));
        assertTrue(sessions.renew(kept.sessionId(), current.generation(), Instant.now()));
        String operation = "lost-" + account.id();
        mutations.prepare(account.id(), operation, kept.sessionId());
        mutations.commit(account.id(), operation);
        connection.sync().hdel(RedisSessionStore.key(kept.userId()), "guard");
        mutations.finish(account.id(), operation);
        assertTrue(
                sessions.authenticate(kept.sessionId(), Instant.now()).isEmpty(),
                "A missing guard cannot preserve old sessions");
    }

    @Test
    void loginWaitsForTheAccountRowAndReadsTheChangedPassword() throws Exception {
        var account = account();
        var started = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pending = new AtomicReference<Future<UserAccountRepository.LockedAccount>>();
            transactions.executeWithoutResult(status -> {
                accounts.lockById(account.id()).orElseThrow();
                pending.set(executor.submit(() -> {
                    started.countDown();
                    return coordinator.lockForLogin(account.email());
                }));
                try {
                    assertTrue(started.await(2, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new RuntimeException(interrupted);
                }
                assertThrows(TimeoutException.class, () -> pending.get().get(100, TimeUnit.MILLISECONDS));
                jdbc.update("UPDATE human_account SET password_hash='changed' WHERE id=?", account.id());
            });
            // The login's one locking read waited for the row and returned the password written under it.
            assertEquals(
                    "changed", pending.get().get(5, TimeUnit.SECONDS).account().passwordHash());
        }
    }

    @Test
    void passwordChangesKeepOnlyTheCurrentSessionAndResetRevokesAll() {
        var account = account();
        var first = coordinator.issue(account);
        var second = coordinator.issue(account);
        try (var sharedConnection = TestRedis.connect(redisUrl)) {
            var shared = new ScriptedRedis(sharedConnection.template(), RedisSessionStore::unavailable);
            var codes = new EmailCodeService(new RedisEmailCodeStore(shared));
            var calls = new ArrayList<String>();
            var events = new UserEvents(
                    TestMybatis.reliableTasks(jdbc.getDataSource(), transactions, JacksonDefaults.mapper()),
                    0,
                    "user-events");
            var passwords = new PasswordService(
                    accounts,
                    mutations,
                    NoOpPasswordEncoder.getInstance(),
                    codes,
                    (action, ip, token) -> calls.add(action),
                    TestRateLimits.of(shared),
                    db.humans,
                    sessions,
                    events);
            assertThrows(
                    ApiException.class,
                    () -> passwords.change(account.id(), first.sessionId(), "wrong", "new-password"));
            assertTrue(sessions.authenticate(second.sessionId(), Instant.now()).isPresent());
            passwords.change(account.id(), first.sessionId(), "password-123", "new-password");
            assertTrue(sessions.authenticate(first.sessionId(), Instant.now()).isPresent());
            assertTrue(sessions.authenticate(second.sessionId(), Instant.now()).isEmpty());
            assertEquals(
                    "new-password",
                    accounts.findById(account.id()).orElseThrow().passwordHash());
            String code = codes.issue(account.email(), "resetPassword", Instant.now());
            passwords.reset(account.email(), code, "reset-password", "password-test", null);
            assertTrue(sessions.authenticate(first.sessionId(), Instant.now()).isEmpty());
            assertEquals(
                    "reset-password",
                    accounts.findById(account.id()).orElseThrow().passwordHash());
            assertTrue(calls.contains("passwordReset"));
            assertThrows(
                    ApiException.class,
                    () -> passwords.reset(account.email(), code, "another-password", "password-test", null));
        }
    }

    private UserAccount account() {
        long id = ids.incrementAndGet();
        var account = new UserAccount(
                id, "user-" + id + "@example.org", "password-123", "User", "", "en", AccountStatus.ACTIVE, 1);
        coordinator.register(account);
        return account;
    }

    private String state(String operation) {
        return jdbc.queryForObject("SELECT state FROM auth_mutation WHERE mutation_id=?", String.class, operation);
    }
}
