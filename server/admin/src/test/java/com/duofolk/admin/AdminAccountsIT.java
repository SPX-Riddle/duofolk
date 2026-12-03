package com.duofolk.admin;

import com.duofolk.admin.mapper.AdminAccountLockMapper;
import com.duofolk.admin.mapper.AdminAccountMapper;
import com.duofolk.admin.mapper.AdminOperationMapper;
import com.duofolk.admin.mapper.AuthMutationMapper;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.config.DeploymentProperties;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.redis.RedisRateLimitStore;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.redis.TaskLeases;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestHttp;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.InternalServiceClients;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.function.Executable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdminAccountsIT {
    private MySQLContainer<?> mysql;
    private GenericContainer<?> redis;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private AdminSessions sessions;
    private TestRedis sessionsConnection;
    private AdminAccounts accounts;
    private AdminAccountMapper accountMapper;
    private AdminAccountLockMapper lockMapper;
    private AuthMutationMapper mutationMapper;
    private AdminOperationMapper operationMapper;
    private AdminTransactions accountTransactions;
    private PlatformTransactionManager manager;
    private RedisClient inspector;
    private StatefulRedisConnection<String, String> inspection;
    private final AtomicLong ids = new AtomicLong(100);
    private final MutableClock clock = new MutableClock();
    private final PasswordEncoder passwords = new PasswordEncoder() {
        @Override
        public String encode(CharSequence raw) {
            return "test-hash:" + raw;
        }

        @Override
        public boolean matches(CharSequence raw, String hash) {
            return encode(raw).equals(hash);
        }
    };
    private static final String INITIAL = "initial-admin-password";
    private static final String CHANGED = "changed-admin-password";

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql()
                .withDatabaseName("admin_accounts")
                .withUrlParam("connectionTimeZone", "UTC")
                .withUrlParam("forceConnectionTimeZoneToSession", "true");
        redis = IntegrationContainers.valkey();
        mysql.start();
        redis.start();
        var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        TestSchema.apply(source, "admin");
        jdbc = new JdbcTemplate(source);
        var manager = new DataSourceTransactionManager(source);
        this.manager = manager;
        transactions = new TransactionTemplate(manager);
        String url = "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379);
        sessionsConnection = TestRedis.connect(url);
        sessions = new AdminSessions(
                new ScriptedRedis(sessionsConnection.template(), AdminErrors::unavailable),
                Duration.ofHours(12),
                clock);
        var template = TestMybatis.template(source, "classpath*:mapper/admin/*.xml");
        accountMapper = template.getMapper(AdminAccountMapper.class);
        lockMapper = template.getMapper(AdminAccountLockMapper.class);
        mutationMapper = template.getMapper(AuthMutationMapper.class);
        operationMapper = template.getMapper(AdminOperationMapper.class);
        accountTransactions = TestMybatis.transactional(
                new AdminTransactions(
                        accountMapper, lockMapper, mutationMapper, operationMapper, sessions, ids::incrementAndGet),
                manager);
        accounts = new AdminAccounts(
                accountMapper, mutationMapper, operationMapper, accountTransactions, sessions, passwords);
        inspector = RedisClient.create(url);
        inspection = inspector.connect();
    }

    @BeforeEach
    void clear() {
        jdbc.update("DELETE FROM auth_mutation");
        jdbc.update("DELETE FROM admin_operation");
        jdbc.update("DELETE FROM admin_account");
        inspection.sync().flushdb();
        clock.now = Instant.now();
    }

    @AfterAll
    void stop() {
        if (inspection != null) {
            inspection.close();
        }
        if (inspector != null) {
            inspector.shutdown();
        }
        if (sessions != null) {
            sessionsConnection.close();
        }
        if (redis != null) {
            redis.stop();
        }
        if (mysql != null) {
            mysql.stop();
        }
    }

    @Test
    void concurrentBootstrapCreatesOnlyOneAccountAndConfigurationNeverResetsIt() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < 3; i++) {
                tasks.add(pool.submit(() -> accounts.initialize("admin", INITIAL)));
            }
            for (var task : tasks) {
                task.get(10, TimeUnit.SECONDS);
            }
        }
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM admin_account", Integer.class));
        accounts.initialize("different", "not-even-valid");
        assertNotNull(accounts.login("admin", INITIAL));
        error("ADMIN_LOGIN_FAILED", () -> accounts.login("different", INITIAL));
    }

    @Test
    void firstPasswordChangeRetainsOnlyCurrentSessionAndOriginalAbsoluteExpiry() {
        accounts.initialize("admin", INITIAL);
        var first = accounts.login("admin", INITIAL);
        var other = accounts.login("admin", INITIAL);
        error("PASSWORD_CHANGE_REQUIRED", () -> accounts.list(first.session().digest(), 0, 20));
        clock.now = clock.now.plusSeconds(3600);
        accounts.changePassword(first.session().digest(), INITIAL, CHANGED);
        var kept = sessions.require(first.credential());
        assertFalse(kept.mustChangePassword());
        assertEquals(first.session().expiresAt(), kept.expiresAt());
        error("AUTH_REQUIRED", () -> sessions.require(other.credential()));
        clock.now = Instant.ofEpochMilli(kept.expiresAt());
        error("AUTH_REQUIRED", () -> sessions.require(first.credential()));
    }

    @Test
    void lostGuardOrLocatorNeverRecreatesOldSessionsAndTransientFailureIsNotLogout() {
        var root = root();
        inspection.sync().del(AdminSessions.guardKey(root.session().owner()));
        error("AUTH_REQUIRED", () -> sessions.require(root.credential()));
        var replacement = accounts.login("admin", CHANGED);
        error("AUTH_REQUIRED", () -> sessions.require(root.credential()));
        inspection.sync().del(AdminSessions.lookup(replacement.session().digest()));
        error("AUTH_REQUIRED", () -> sessions.require(replacement.credential()));
        try (var unavailableConnection = TestRedis.connect("redis://127.0.0.1:1")) {
            var unavailable = new AdminSessions(
                    new ScriptedRedis(unavailableConnection.template(), AdminErrors::unavailable),
                    Duration.ofHours(12));
            error("AUTH_SERVICE_UNAVAILABLE", () -> unavailable.require(root.credential()));
        }
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM admin_account", Integer.class));
    }

    @Test
    void roleDisableAndResetRevokeEveryOldSessionAndEnablingDoesNotRestoreThem() {
        var root = root();
        var created = accounts.create(root.session().digest(), "operator", "admin");
        long id = Long.parseLong(created.admin().id());
        var first = accounts.login("operator", created.initialPassword());
        accounts.changePassword(first.session().digest(), created.initialPassword(), CHANGED);
        error("ADMIN_ROLE_REQUIRED", () -> accounts.list(first.session().digest(), 0, 20));
        accounts.update(root.session().digest(), id, "superAdmin", null);
        error("AUTH_REQUIRED", () -> sessions.require(first.credential()));
        var promoted = accounts.login("operator", CHANGED);
        assertEquals(
                "superAdmin", sessions.require(promoted.credential()).role().value());
        accounts.update(root.session().digest(), id, null, "disabled");
        error("AUTH_REQUIRED", () -> sessions.require(promoted.credential()));
        error("ADMIN_LOGIN_FAILED", () -> accounts.login("operator", CHANGED));
        accounts.update(root.session().digest(), id, "admin", "enabled");
        error("AUTH_REQUIRED", () -> sessions.require(promoted.credential()));
        var enabled = accounts.login("operator", CHANGED);
        String random = accounts.resetPassword(root.session().digest(), id);
        assertEquals(16, random.length());
        error("AUTH_REQUIRED", () -> sessions.require(enabled.credential()));
        assertTrue(accounts.login("operator", random).session().mustChangePassword());
        accounts.setPassword(root.session().digest(), id, INITIAL);
        assertTrue(accounts.login("operator", INITIAL).session().mustChangePassword());
    }

    @Test
    void superAdministratorCannotBeResetOrSelfDemotedAndRejectedWritesDoNotRevoke() {
        var root = root();
        long id = Long.parseLong(root.session().owner());
        error(
                "SUPER_ADMIN_PASSWORD_SELF_ONLY",
                () -> accounts.setPassword(root.session().digest(), id, INITIAL));
        error(
                "SUPER_ADMIN_PASSWORD_SELF_ONLY",
                () -> accounts.resetPassword(root.session().digest(), id));
        error("LAST_SUPER_ADMIN", () -> accounts.update(root.session().digest(), id, "admin", null));
        error("LAST_SUPER_ADMIN", () -> accounts.update(root.session().digest(), id, null, "disabled"));
        assertNotNull(sessions.require(root.credential()));
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM auth_mutation WHERE state IN ('prepared','committed')", Integer.class));
    }

    @Test
    void concurrentAdministratorsCannotDemoteEachOtherAndRemoveLastSuperAdmin() throws Exception {
        var first = root();
        var created = accounts.create(first.session().digest(), "second", "superAdmin");
        var second = accounts.login("second", created.initialPassword());
        accounts.changePassword(second.session().digest(), created.initialPassword(), CHANGED);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> {
                demoteAfter(start, first, Long.parseLong(second.session().owner()));
                return null;
            });
            var b = pool.submit(() -> {
                demoteAfter(start, second, Long.parseLong(first.session().owner()));
                return null;
            });
            start.countDown();
            a.get(10, TimeUnit.SECONDS);
            b.get(10, TimeUnit.SECONDS);
        }
        assertTrue(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM admin_account WHERE role='superAdmin' AND status='enabled'",
                        Integer.class)
                >= 1);
    }

    @Test
    void passwordVerifiedBeforeResetCannotCreateSessionAfterReset() throws Exception {
        var root = root();
        var created = accounts.create(root.session().digest(), "operator", "admin");
        var verified = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        PasswordEncoder paused = new PasswordEncoder() {
            @Override
            public String encode(CharSequence raw) {
                return passwords.encode(raw);
            }

            @Override
            public boolean matches(CharSequence raw, String hash) {
                boolean matches = passwords.matches(raw, hash);
                verified.countDown();
                try {
                    assertTrue(resume.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
                return matches;
            }
        };
        var otherReplica = new AdminAccounts(
                accountMapper, mutationMapper, operationMapper, accountTransactions, sessions, paused);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var login = pool.submit(() -> otherReplica.login("operator", created.initialPassword()));
            assertTrue(verified.await(10, TimeUnit.SECONDS));
            accounts.setPassword(
                    root.session().digest(), Long.parseLong(created.admin().id()), CHANGED);
            resume.countDown();
            assertInstanceOf(
                    ApiException.class,
                    assertThrows(ExecutionException.class, () -> login.get(10, TimeUnit.SECONDS))
                            .getCause());
        } finally {
            resume.countDown();
        }
    }

    @Test
    void committedMutationRecoversAndStaleRecoveryDoesNotInvalidateNewLogin() {
        var root = root();
        long id = Long.parseLong(root.session().owner());
        String previous = sessions.guard(id);
        String next = AdminSessions.newGuard(3);
        String operation = "crashed";
        seed(operation, id, "committed", previous, next, root.session().digest());
        assertTrue(sessions.block(id, operation, previous));
        jdbc.update("UPDATE admin_account SET auth_version=3 WHERE id=?", id);
        error("AUTH_SERVICE_UNAVAILABLE", () -> sessions.require(root.credential()));
        accounts.recover(Instant.now());
        assertNotNull(sessions.require(root.credential()));
        var fresh = accounts.login("admin", CHANGED);
        accounts.finish(operation);
        assertNotNull(sessions.require(fresh.credential()));
        assertFalse(sessions.block(id, operation, previous));
    }

    @Test
    void preparedMutationAbortsAfterCrashWithoutApplyingPasswordOrLosingOldSession() {
        var root = root();
        long id = Long.parseLong(root.session().owner());
        String previous = sessions.guard(id);
        seed("prepared-crash", id, "prepared", previous, AdminSessions.newGuard(3), null);
        assertTrue(sessions.block(id, "prepared-crash", previous));
        accounts.recover(Instant.now().plusSeconds(60));
        assertNotNull(sessions.require(root.credential()));
        assertNotNull(accounts.login("admin", CHANGED));
        assertFalse(sessions.block(id, "prepared-crash", previous));
    }

    @Test
    void lostSessionDuringCommittedRecoveryIsNeverResurrected() {
        var root = root();
        long id = Long.parseLong(root.session().owner());
        String previous = sessions.guard(id);
        String operation = "lost-kept-session";
        seed(
                operation,
                id,
                "committed",
                previous,
                AdminSessions.newGuard(3),
                root.session().digest());
        sessions.block(id, operation, previous);
        sessions.logout(root.session().digest());
        jdbc.update("UPDATE admin_account SET auth_version=3 WHERE id=?", id);
        accounts.recover(Instant.now());
        error("AUTH_REQUIRED", () -> sessions.require(root.credential()));
        assertNotNull(accounts.login("admin", CHANGED));
    }

    @Test
    void loginLimitsAreIndependentAndFailedAuthenticationNeverCreatesSession() {
        accounts.initialize("admin", INITIAL);
        var limits = new AdminLoginLimits(
                new ScriptedRedis(sessionsConnection.template(), AdminErrors::unavailable),
                new RedisRateLimitStore(sessionsConnection.template()),
                10,
                15,
                50);
        for (int i = 0; i < 10; i++) {
            limits.check("admin", "test-ip");
            limits.failed("admin");
        }
        error("RATE_LIMITED", () -> limits.check("admin", "other-ip"));
        limits.check("other-admin", "other-ip");
        for (int i = 0; i < 50; i++) {
            limits.check("name-" + i, "one-ip");
        }
        error("RATE_LIMITED", () -> limits.check("another", "one-ip"));
        error("ADMIN_LOGIN_FAILED", () -> accounts.login("absent", INITIAL));
        error("ADMIN_LOGIN_FAILED", () -> accounts.login("admin", "wrong"));
        assertTrue(inspection.sync().keys("admin:session-lookup:*").isEmpty());
    }

    @Test
    void operationRecordsAndQueriesDoNotExposePasswords() {
        var root = root();
        var created = accounts.create(root.session().digest(), "operator", "admin");
        accounts.setPassword(
                root.session().digest(), Long.parseLong(created.admin().id()), INITIAL);
        String records =
                JacksonDefaults.mapper().writeValueAsString(jdbc.queryForList("SELECT * FROM admin_operation"));
        assertFalse(records.contains(INITIAL));
        assertFalse(records.contains(CHANGED));
        assertFalse(records.contains(created.initialPassword()));
        String views = JacksonDefaults.mapper()
                .writeValueAsString(accounts.list(root.session().digest(), 0, 100));
        assertFalse(views.contains("passwordHash"));
        assertFalse(views.contains(INITIAL));
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation", Integer.class) >= 3);
    }

    @Test
    void retentionRemovesOnlyTerminalRecordsAndPreservesPendingRecovery() {
        var root = root();
        long id = Long.parseLong(root.session().owner());
        seed("still-prepared", id, "prepared", sessions.guard(id), AdminSessions.newGuard(3), null);
        jdbc.update("UPDATE auth_mutation SET updated_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 400 DAY)");
        jdbc.update("UPDATE admin_operation SET updated_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 400 DAY)");
        jdbc.update("""
            INSERT INTO admin_operation(operation_id,operator_id,action,target_type,target_id,
            state,error_code,created_at,updated_at)
            VALUES ('still-pending',?,'resetPassword','admin',?,'pending',NULL,
                DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 400 DAY),DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 400 DAY))
            """, id, id);
        accounts.prune(Instant.now(), 365);
        assertEquals(
                List.of("still-prepared"), jdbc.queryForList("SELECT mutation_id FROM auth_mutation", String.class));
        assertEquals(
                List.of("still-pending"), jdbc.queryForList("SELECT operation_id FROM admin_operation", String.class));
    }

    @Test
    void lostManagementResponseRecoversByReceiptAndRetriesCannotChangeContent() {
        var root = root();
        var backend = new ReceiptBackend();
        var manager = managementOperations(backend);
        backend.loseResponse = true;
        assertEquals(
                "pending",
                manager.execute(
                                root.session().digest(),
                                "batch-1",
                                "inviteCreate",
                                null,
                                Map.of("count", 2, "note", "Team"))
                        .status());
        assertEquals(
                "completed", manager.status(root.session().digest(), "batch-1").status());
        assertEquals(
                "completed",
                manager.execute(
                                root.session().digest(),
                                "batch-1",
                                "inviteCreate",
                                null,
                                Map.of("note", "Team", "count", 2))
                        .status());
        assertEquals(1, backend.executions);
        error(
                "IDEMPOTENCY_CONFLICT",
                () -> manager.execute(
                        root.session().digest(), "batch-1", "inviteCreate", null, Map.of("count", 3, "note", "Team")));
        String audit = JacksonDefaults.mapper().writeValueAsString(jdbc.queryForList("SELECT * FROM admin_operation"));
        assertFalse(audit.contains("Team"));
    }

    @Test
    void warningProgressAndPermanentFailureRemainAccurateAndLowRoleCannotAdjustLimits() {
        var root = root();
        var backend = new ReceiptBackend();
        var manager = managementOperations(backend);
        backend.warningPending = true;
        assertEquals(
                "pending",
                manager.execute(
                                root.session().digest(),
                                "warning-one",
                                "warning",
                                "42",
                                Map.of("userId", "42", "text", "Sensitive warning"))
                        .status());
        backend.warningPending = false;
        manager.recover();
        assertEquals(
                "completed",
                manager.status(root.session().digest(), "warning-one").status());
        backend.reject = true;
        error(
                "USER_DEACTIVATED",
                () -> manager.execute(
                        root.session().digest(), "ban-one", "ban", "43", Map.of("userId", "43", "reason", "Reason")));
        assertEquals(
                "failed", manager.status(root.session().digest(), "ban-one").status());
        var created = accounts.create(root.session().digest(), "ordinary", "admin");
        var normal = accounts.login("ordinary", created.initialPassword());
        accounts.changePassword(normal.session().digest(), created.initialPassword(), CHANGED);
        error(
                "ADMIN_ROLE_REQUIRED",
                () -> manager.execute(
                        normal.session().digest(),
                        "limit-one",
                        "agentLimit",
                        "42",
                        Map.of("userId", "42", "limit", 10)));
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM admin_operation WHERE operation_id='limit-one'", Integer.class));
        assertFalse(JacksonDefaults.mapper()
                .writeValueAsString(jdbc.queryForList("SELECT * FROM admin_operation"))
                .contains("Sensitive warning"));
        backend.reject = false;
        backend.warningFailed = true;
        assertEquals(
                "failed",
                manager.execute(
                                root.session().digest(),
                                "warning-failed",
                                "warning",
                                "42",
                                Map.of("userId", "42", "text", "Failure"))
                        .status());
        error(
                "INTERNAL",
                () -> manager.execute(
                        root.session().digest(),
                        "warning-failed",
                        "warning",
                        "42",
                        Map.of("userId", "42", "text", "Failure")));
    }

    private ManagementOperations managementOperations(ManagementBackend backend) {
        var recorder = TestMybatis.transactional(new AdminOperationRecorder(operationMapper, accounts), manager);
        return new ManagementOperations(operationMapper, recorder, accounts, backend);
    }

    /**
     * The scheduled tasks on two replicas sharing MySQL and Valkey (09 section 5.7): one replica runs each task, and
     * the other takes over once the first one's lease lapses. Each statement opens a connection of the test's data
     * source, so the MySQL counts include the connection setup; they compare runs, not budgets.
     */
    @Test
    void oneReplicaRunsTheScheduledTasksAndTheOtherTakesOver() throws Exception {
        var lease = Duration.ofMillis(500);
        var operations = managementOperations(new ReceiptBackend());
        // A connection of its own, so the counter sees every command the leases send.
        var leases = TestRedis.connect("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379));
        var counter = new AccessCounter().count(mysql).count(leases);
        var a = new AdminMaintenance(accounts, operations, 30, new TaskLeases(leases.template(), lease));
        var b = new AdminMaintenance(accounts, operations, 30, new TaskLeases(leases.template(), lease));
        AccessCounter.Action holder = () -> {
            a.recoverAccounts();
            a.recoverManagement();
            a.prune();
        };
        AccessCounter.Action other = () -> {
            b.recoverAccounts();
            b.recoverManagement();
            b.prune();
        };
        try (leases;
                counter) {
            holder.run();
            report("idle admin tasks, before leases", counter.during(() -> {
                accounts.recover(Instant.now());
                operations.recover();
                accounts.prune(Instant.now(), 30);
            }));
            var alone = counter.during(holder);
            report("idle admin tasks, lease holder", alone);
            var second = counter.during(other);
            report("idle admin tasks, other replica", second);
            assertEquals(0, second.mysql(), "the other replica runs no task while the holder's lease runs");
            Thread.sleep(lease.toMillis() + 200);
            assertEquals(alone.mysql(), counter.during(other).mysql(), "taken over once the lease lapsed");
        }
    }

    private static void report(String operation, AccessCounter.Counts used) {
        System.out.printf(
                "ACCESS %s 1: MySQL %d, Valkey %d, HTTP %d%n", operation, used.mysql(), used.valkey(), used.http());
    }

    private static final class ReceiptBackend extends ManagementBackend {
        int executions;
        boolean loseResponse;
        boolean warningPending;
        boolean warningFailed;
        boolean reject;

        ReceiptBackend() {
            this(new DeploymentProperties(
                    "test-secret-with-at-least-thirty-two-bytes", null, "UTC", 16000, 20971520, 30, ""));
        }

        private ReceiptBackend(DeploymentProperties deployment) {
            super(
                    deployment,
                    new InternalServiceClients(deployment, TestHttp.TIMEOUTS),
                    "http://127.0.0.1:1",
                    "http://127.0.0.1:1");
        }

        @Override
        public JsonNode execute(String action, Map<String, Object> body) {
            executions++;
            if (reject) {
                throw AdminErrors.error(ProtocolError.USER_DEACTIVATED, "Deactivated");
            }
            if (loseResponse) {
                throw new ApiException(ErrorCode.UNAVAILABLE, "Response lost after commit");
            }
            return receipt(action, body.get("operationId").toString());
        }

        @Override
        public JsonNode receipt(String action, String id) {
            return JacksonDefaults.mapper()
                    .valueToTree(
                            "warning".equals(action)
                                    ? Map.of(
                                            "operationId",
                                            id,
                                            "status",
                                            warningFailed ? "failed" : warningPending ? "pending" : "completed")
                                    : Map.of("batchId", id, "codes", List.of("TEST-CODE-AAAA")));
        }
    }

    private void seed(String operation, long id, String state, String previous, String next, String keep) {
        jdbc.update("""
            INSERT INTO auth_mutation VALUES (?,?,?,?,?,?,?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, operation, id, state, 2, 3, previous, next, keep);
    }

    private AdminSessions.Issued root() {
        accounts.initialize("admin", INITIAL);
        var root = accounts.login("admin", INITIAL);
        accounts.changePassword(root.session().digest(), INITIAL, CHANGED);
        return root;
    }

    private void demoteAfter(CountDownLatch start, AdminSessions.Issued actor, long target)
            throws InterruptedException {
        start.await();
        try {
            accounts.update(actor.session().digest(), target, "admin", null);
        } catch (ApiException expected) {
            assertTrue(Set.of("AUTH_REQUIRED", "AUTH_SERVICE_UNAVAILABLE", "ADMIN_ROLE_REQUIRED", "LAST_SUPER_ADMIN")
                    .contains(expected.error().name()));
        }
    }

    private static void error(String name, Executable operation) {
        assertEquals(name, assertThrows(ApiException.class, operation).error().name());
    }

    private static final class MutableClock extends Clock {
        volatile Instant now = Instant.now();

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
