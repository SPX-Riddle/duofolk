package com.duofolk.user.connection;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.AccountRecord;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.TestRateLimits;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.agent.AgentService;
import com.duofolk.user.agent.dto.ConnectorInfo;
import com.duofolk.user.agent.dto.OnboardRequest;
import com.duofolk.user.auth.CredentialAuthentication;
import com.duofolk.user.auth.RandomCredentials;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.auth.SessionRecord;
import com.duofolk.user.auth.SessionService;
import com.duofolk.user.events.UserEvents;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConnectionTicketsIT {
    private MySQLContainer<?> mysql;
    private GenericContainer<?> valkey;
    private JdbcTemplate jdbc;
    private ScriptedRedis redis;
    private TestRedis redisConnection;
    private RedisSessionStore store;
    private TestRedis storeConnection;
    private SessionService sessions;
    private ConnectionTicketService tickets;
    private TicketAuthority authority;
    private AgentService agents;
    private final AtomicLong ids = new AtomicLong(8000000);
    private long owner;

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql().withDatabaseName("account_tickets");
        mysql.start();
        valkey = IntegrationContainers.valkey();
        valkey.start();
        var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        jdbc = new JdbcTemplate(source);
        TestSchema.apply(source, "user");
        String address = "redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379);
        redisConnection = TestRedis.connect(address);
        redis = new ScriptedRedis(redisConnection.template(), RedisSessionStore::unavailable);
        storeConnection = TestRedis.connect(address);
        store = new RedisSessionStore(
                new ScriptedRedis(storeConnection.template(), RedisSessionStore::unavailable), Duration.ofDays(30));
        sessions = new SessionService(store, Duration.ofDays(30));
        var db = new UserTestSupport(jdbc);
        authority = new TicketAuthority(new CredentialAuthentication(sessions, db.credentials, null), store);
        tickets = service();
        var manager = new DataSourceTransactionManager(source);
        owner = ids.incrementAndGet();
        new TransactionTemplate(manager)
                .executeWithoutResult(s -> db.accounts()
                        .insert(new UserAccount(
                                owner, "tickets@example.org", "hash", "Owner", "", "en", AccountStatus.ACTIVE, 1)));
        var events = new UserEvents(
                TestMybatis.reliableTasks(
                        jdbc.getDataSource(), new TransactionTemplate(manager), JacksonDefaults.mapper()),
                0,
                "user-events");
        agents = db.agentService(manager, events, db.userIds(manager), "https://example.org", "", 3);
    }

    @AfterAll
    void close() {
        if (store != null) {
            storeConnection.close();
        }
        if (redis != null) {
            redisConnection.close();
        }
        if (valkey != null) {
            valkey.stop();
        }
        if (mysql != null) {
            mysql.stop();
        }
    }

    private ConnectionTicketService service() {
        return new ConnectionTicketService(redis, authority, TestRateLimits.of(redis));
    }

    /** What the gateway signs for a request that authenticated with this session. */
    private static CurrentIdentity identity(SessionRecord session) {
        return new CurrentIdentity(
                session.userId(),
                CurrentIdentity.SubjectType.HUMAN,
                null,
                CurrentIdentity.CredentialKind.HUMAN_SESSION,
                RandomCredentials.digest(session.sessionId()),
                Instant.now().plusSeconds(30),
                session.generation(),
                session.authorizationVersion());
    }

    private CurrentIdentity agentIdentity(String agentId, String token, long statusVersion) {
        return new CurrentIdentity(
                agentId,
                CurrentIdentity.SubjectType.AGENT,
                Long.toString(owner),
                CurrentIdentity.CredentialKind.AGENT_TOKEN,
                RandomCredentials.digest(token),
                Instant.now().plusSeconds(30),
                null,
                statusVersion);
    }

    @Test
    void websocketActivityRenewsOnlyExistingBoundSessionAndCannotReviveLogout() {
        var session = sessions.create(Long.toString(owner), Instant.now());
        var ticket = tickets.issue(identity(session), "web");
        var grant = tickets.consume(ticket.ticket(), "web", Instant.now());
        authority.activity(grant);
        assertTrue(store.getByDigest(grant.subjectId(), grant.credentialId()).isPresent());
        sessions.revoke(session.sessionId());
        assertThrows(ApiException.class, () -> authority.activity(grant));
        assertFalse(store.getByDigest(grant.subjectId(), grant.credentialId()).isPresent());
        assertFalse(store.renewByDigest(
                grant.subjectId(),
                grant.credentialId(),
                grant.sessionGeneration(),
                Instant.now(),
                Duration.ofDays(30)));
    }

    @Test
    void crossReplicaAtomicConsumptionRejectsMismatchExpiryAndReplayWithoutStoringRawCredentials() throws Exception {
        var session = sessions.create(Long.toString(owner), Instant.now());
        var identity = identity(session);
        var ticket = tickets.issue(identity, "web");
        assertEquals(
                "CREDENTIAL_NOT_ALLOWED",
                assertThrows(ApiException.class, () -> tickets.issue(identity, "agent"))
                        .error()
                        .name());
        assertThrows(ApiException.class, () -> tickets.consume(ticket.ticket(), "agent", Instant.now()));
        String stored =
                redis.execute(c -> c.template().opsForValue().get(ConnectionTicketService.key(ticket.ticket())));
        assertFalse(stored.contains(ticket.ticket()));
        assertFalse(stored.contains(session.sessionId()));
        var gate = new CountDownLatch(1);
        var successes = new AtomicLong();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<?>>();
            for (int i = 0; i < 10; i++) {
                futures.add(workers.submit(() -> {
                    gate.await();
                    try {
                        service().consume(ticket.ticket(), "web", Instant.now());
                        successes.incrementAndGet();
                    } catch (ApiException expected) {
                        assertEquals(ErrorCode.CREDENTIAL_INVALID, expected.error());
                    }
                    return null;
                }));
            }
            gate.countDown();
            for (var future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        }
        assertEquals(1, successes.get());
        var expired = tickets.issue(identity, "web");
        assertThrows(
                ApiException.class,
                () -> tickets.consume(expired.ticket(), "web", Instant.now().plusSeconds(31)));
    }

    @Test
    void logoutAndGuardLossInvalidateOutstandingTicketsButOtherDeviceSurvives() {
        var first = sessions.create(Long.toString(owner), Instant.now());
        var second = sessions.create(Long.toString(owner), Instant.now());
        var ticket = tickets.issue(identity(first), "web");
        sessions.revoke(first.sessionId());
        assertThrows(ApiException.class, () -> tickets.consume(ticket.ticket(), "web", Instant.now()));
        var survivor = tickets.issue(identity(second), "web");
        assertEquals(
                Long.toString(owner),
                tickets.consume(survivor.ticket(), "web", Instant.now()).subjectId());
        var guardTicket = tickets.issue(identity(second), "web");
        redis.execute(
                c -> c.template().opsForHash().delete(AccountRecord.key(Long.toString(owner)), AccountRecord.GUARD));
        var fresh = sessions.create(Long.toString(owner), Instant.now());
        assertThrows(ApiException.class, () -> tickets.consume(guardTicket.ticket(), "web", Instant.now()));
        assertTrue(sessions.authenticate(fresh.sessionId(), Instant.now()).isPresent());
    }

    @Test
    void agentTicketsDoNotReviveAcrossDeactivationAndRestorationWithOriginalToken() {
        var code = agents.issueCode(owner);
        var agent = agents.onboard(new OnboardRequest(
                code.code(), "ticket-install", "codex", new ConnectorInfo("1", "linux", "arm64"), null));
        var old = tickets.issue(agentIdentity(agent.agent().id(), agent.credential(), 1), "agent");
        jdbc.update(
                "UPDATE agent SET status='deactivated',status_version=status_version+1 WHERE id=?",
                agent.agent().id());
        // The gateway refuses a deactivated Agent before a ticket is requested; the issued one is rechecked.
        assertThrows(ApiException.class, () -> tickets.consume(old.ticket(), "agent", Instant.now()));
        jdbc.update(
                "UPDATE agent SET status='active',status_version=status_version+1 WHERE id=?",
                agent.agent().id());
        var fresh = tickets.issue(agentIdentity(agent.agent().id(), agent.credential(), 3), "agent");
        var grant = tickets.consume(fresh.ticket(), "agent", Instant.now());
        assertEquals(3, grant.statusVersion());
        jdbc.update("UPDATE `user` SET status='banned' WHERE id=?", owner);
        try {
            assertThrows(ApiException.class, () -> authority.recheck(grant));
        } finally {
            jdbc.update("UPDATE `user` SET status='active' WHERE id=?", owner);
        }
    }

    @Test
    void ticketLimitIsSharedByInstances() throws Exception {
        var session = sessions.create(Long.toString(owner), Instant.now());
        var identity = identity(session);
        // Stable fixed window for this test; do not race a wall-clock minute boundary.
        long second = Instant.now().getEpochSecond() % 60;
        if (second > 55) {
            Thread.sleep((61 - second) * 1000);
        }
        for (int i = 0; i < 20; i++) {
            service().issue(identity, "web");
        }
        assertEquals(
                ErrorCode.RATE_LIMITED,
                assertThrows(ApiException.class, () -> service().issue(identity, "web"))
                        .error());
    }
}
