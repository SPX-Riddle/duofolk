package com.duofolk.admin;

import com.duofolk.admin.dto.BanRequest;
import com.duofolk.admin.dto.InviteBatchRequest;
import com.duofolk.admin.dto.OperationRequest;
import com.duofolk.admin.dto.VoidInvitesRequest;
import com.duofolk.admin.dto.WarningRequest;
import com.duofolk.admin.mapper.AdminAccountLockMapper;
import com.duofolk.admin.mapper.AdminAccountMapper;
import com.duofolk.admin.mapper.AdminOperationMapper;
import com.duofolk.admin.mapper.AuthMutationMapper;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.config.DeploymentProperties;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestHttp;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.common.web.IdentityInterceptor;
import com.duofolk.common.web.InternalServiceClients;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import tools.jackson.databind.JsonNode;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What the administrator's management operations send from the admin service: its MySQL statements, Valkey round
 * trips and commands, and its calls to user and chat, counted as HTTP. What user and chat do for each call is counted
 * by their own tests. The admin service forwards a request whatever it holds, so a void of one code and of a hundred
 * must cost the same here.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ManagementAccessIT {
    private MySQLContainer<?> mysql;
    private GenericContainer<?> valkey;
    private TestRedis redis;
    private AccessCounter counter;
    private ManagementController controller;
    private HttpServletRequest request;
    private final AtomicLong ids = new AtomicLong(100);
    private final AtomicLong roundTrips = new AtomicLong();

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql()
                .withDatabaseName("admin_management")
                .withUrlParam("connectionTimeZone", "UTC")
                .withUrlParam("forceConnectionTimeZoneToSession", "true")
                .withUrlParam("useLocalSessionState", "true");
        valkey = IntegrationContainers.valkey();
        mysql.start();
        valkey.start();
        // One reused connection keeps connection setup out of the counts, as a pooled connection does.
        var source = new SingleConnectionDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword(), true);
        TestSchema.apply(source, "admin");
        var manager = new DataSourceTransactionManager(source);
        redis = TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379));
        counter = new AccessCounter().count(mysql).count(redis);
        var counted = new StringRedisTemplate(redis.factory()) {
            @Override
            public <T> T execute(RedisCallback<T> action, boolean exposeConnection, boolean pipeline) {
                roundTrips.incrementAndGet();
                return super.execute(action, exposeConnection, pipeline);
            }
        };
        var sessions = new AdminSessions(
                new ScriptedRedis(counted, AdminErrors::unavailable), Duration.ofHours(12), Clock.systemUTC());
        var template = TestMybatis.template(source, "classpath*:mapper/admin/*.xml");
        var operations = template.getMapper(AdminOperationMapper.class);
        var mutations = template.getMapper(AuthMutationMapper.class);
        var accountTransactions = TestMybatis.transactional(
                new AdminTransactions(
                        template.getMapper(AdminAccountMapper.class),
                        template.getMapper(AdminAccountLockMapper.class),
                        mutations,
                        operations,
                        sessions,
                        ids::incrementAndGet),
                manager);
        var accounts = new AdminAccounts(
                template.getMapper(AdminAccountMapper.class),
                mutations,
                operations,
                accountTransactions,
                sessions,
                NoOpPasswordEncoder.getInstance());
        var recorder = TestMybatis.transactional(new AdminOperationRecorder(operations, accounts), manager);
        var backend = new CountingBackend();
        controller = new ManagementController(
                accounts, backend, new ManagementOperations(operations, recorder, accounts, backend));
        accounts.initialize("admin", "initial-admin-password");
        var root = accounts.login("admin", "initial-admin-password");
        accounts.changePassword(root.session().digest(), "initial-admin-password", "changed-admin-password");
        var identity = new CurrentIdentity(
                root.session().owner(),
                CurrentIdentity.SubjectType.ADMIN,
                null,
                CurrentIdentity.CredentialKind.ADMIN_SESSION,
                root.session().digest(),
                Instant.now().plusSeconds(30),
                null,
                0);
        request = (HttpServletRequest) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {HttpServletRequest.class},
                (proxy, method, args) ->
                        method.getName().equals("getAttribute") && IdentityInterceptor.ATTRIBUTE.equals(args[0])
                                ? identity
                                : null);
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

    @Test
    void managementOperationsCostAFixedNumberOfAccesses() throws Exception {
        controller.ban("42", new BanRequest(operation(), "Reason"), request);
        report("admin ban", 1, during(() -> controller.ban("42", new BanRequest(operation(), "Reason"), request)));
        report("admin unban", 1, during(() -> controller.unban("42", new OperationRequest(operation()), request)));
        report(
                "admin warning",
                1,
                during(() -> controller.warning("42", new WarningRequest(operation(), "Be kind"), request)));
        report(
                "admin invite create",
                100,
                during(() -> controller.generate(new InviteBatchRequest(operation(), 100, "Team"), request)));
        var voidOne = during(() -> controller.revoke(new VoidInvitesRequest(operation(), null, codes(1)), request));
        var voidHundred =
                during(() -> controller.revoke(new VoidInvitesRequest(operation(), null, codes(100)), request));
        report("admin invite void (codes)", 1, voidOne);
        report("admin invite void (codes)", 100, voidHundred);
        assertEquals(voidOne.toString(), voidHundred.toString());
        report("admin user list", 20, during(() -> controller.users("", null, null, null, 20, request)));
        report("admin user detail", 1, during(() -> controller.user("42", 0, request)));
    }

    private record Used(AccessCounter.Counts counts, long valkeyCalls) {
        @Override
        public String toString() {
            return "MySQL " + counts.mysql() + ", Valkey " + valkeyCalls + " round trips (" + counts.valkey()
                    + " commands), HTTP " + counts.http();
        }
    }

    private Used during(AccessCounter.Action action) throws Exception {
        long before = roundTrips.get();
        var counts = counter.during(action);
        return new Used(counts, roundTrips.get() - before);
    }

    private static void report(String operation, int count, Used used) {
        System.out.printf("ACCESS %s %d: %s%n", operation, count, used);
    }

    private static String operation() {
        return UUID.randomUUID().toString();
    }

    private static List<String> codes(int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> "ABCD-EFGH-" + (1000 + i))
                .toList();
    }

    /** User and chat answering every call at once, each call counted once. */
    private final class CountingBackend extends ManagementBackend {
        CountingBackend() {
            this(new DeploymentProperties(
                    "test-secret-with-at-least-thirty-two-bytes", null, "UTC", 16000, 20971520, 30, ""));
        }

        private CountingBackend(DeploymentProperties deployment) {
            super(
                    deployment,
                    new InternalServiceClients(deployment, TestHttp.TIMEOUTS),
                    "http://127.0.0.1:1",
                    "http://127.0.0.1:1");
        }

        @Override
        public JsonNode users(Map<String, Object> query) {
            counter.http();
            return JacksonDefaults.mapper().valueToTree(Map.of("items", List.of()));
        }

        @Override
        public JsonNode user(String id, long after) {
            counter.http();
            return JacksonDefaults.mapper().valueToTree(Map.of("id", id, "type", "human"));
        }

        @Override
        public JsonNode execute(String action, Map<String, Object> body) {
            counter.http();
            return JacksonDefaults.mapper()
                    .valueToTree(
                            "warning".equals(action)
                                    ? Map.of("status", "completed")
                                    : Map.of("operationId", body.get("operationId")));
        }
    }
}
