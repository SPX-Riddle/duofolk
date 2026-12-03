package com.duofolk.user.agent;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.TestRateLimits;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.account.AccountLifecycle;
import com.duofolk.user.account.AvatarStore;
import com.duofolk.user.account.InternalDirectoryController;
import com.duofolk.user.account.ProfileService;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.account.UserIdGenerator;
import com.duofolk.user.account.UserIdSequenceTransactions;
import com.duofolk.user.account.dto.FriendRemarksRequest;
import com.duofolk.user.account.dto.InvitationView;
import com.duofolk.user.account.dto.LifecycleOperationView;
import com.duofolk.user.account.dto.ManagementCommand;
import com.duofolk.user.account.dto.ProfilePatchRequest;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.agent.dto.ConnectorInfo;
import com.duofolk.user.agent.dto.OnboardRequest;
import com.duofolk.user.agent.dto.OnboardingCodeView;
import com.duofolk.user.agent.dto.OnboardingResult;
import com.duofolk.user.api.AuthenticationRequest;
import com.duofolk.user.api.FriendRemark;
import com.duofolk.user.auth.CredentialAuthentication;
import com.duofolk.user.auth.RandomCredentials;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.auth.SessionService;
import com.duofolk.user.connection.ConnectionTicketService;
import com.duofolk.user.connection.TicketAuthority;
import com.duofolk.user.events.AccountEventReceipts;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.events.dto.EventReceiptRequest;
import com.duofolk.user.friend.FriendDirectory;
import com.duofolk.user.friend.FriendService;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccountOnboardingIT {
    private MySQLContainer<?> mysql;
    private GenericContainer<?> valkey;
    private JdbcTemplate jdbc;
    private UserTestSupport db;
    private DataSourceTransactionManager manager;
    private ScriptedRedis redis;
    private TestRedis redisConnection;
    private AgentService agents;
    private UserEvents events;
    private final AtomicLong ids = new AtomicLong(3000000);
    private UserIdGenerator userIds;

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql().withDatabaseName("account_onboarding");
        mysql.start();
        valkey = IntegrationContainers.valkey();
        valkey.start();
        var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        jdbc = new JdbcTemplate(source);
        db = new UserTestSupport(jdbc);
        manager = new DataSourceTransactionManager(source);
        TestSchema.apply(source, "user");
        userIds = db.userIds(manager);
        redisConnection = TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379));
        redis = new ScriptedRedis(redisConnection.template(), RedisSessionStore::unavailable);
        events = new UserEvents(
                TestMybatis.reliableTasks(
                        jdbc.getDataSource(), new TransactionTemplate(manager), JacksonDefaults.mapper()),
                0,
                "user-events");
        agents = service();
    }

    @AfterAll
    void close() {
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

    private AgentService service() {
        return db.agentService(manager, events, userIds, "https://example.org/nested/chat", "", 3);
    }

    private long owner() {
        long id = userIds.next();
        var account = new UserAccount(
                id, "owner" + id + "@example.org", "test", "Owner", "", "zh-CN", AccountStatus.ACTIVE, 1);
        new TransactionTemplate(manager).executeWithoutResult(s -> db.accounts().insert(account));
        return id;
    }

    @Test
    void databaseUserIdSegmentsDoNotOverlap() {
        var first = db.userIds(manager);
        var second = db.userIds(manager);
        long a = first.next();
        long b = second.next();
        long c = first.next();
        // Each replica hands out increasing IDs inside its own segment; segments never overlap, so the
        // first replica's remaining numbers stay below the second replica's segment.
        assertTrue(a >= 10_000 && a < c && c < b, "segments are reserved and do not overlap");
        assertTrue(Long.toString(c).length() >= 5);
        assertTrue(db.userIds(manager).next() > b, "a new replica reserves above every issued segment");
    }

    private OnboardRequest request(String code, String install) {
        return new OnboardRequest(code, install, "codex", new ConnectorInfo("1.2.3", "darwin", "arm64"), null);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    @Test
    void emailIsOnlyReturnedByAuthenticatedSelfProjection() {
        long owner = owner();
        var users = new UserDirectory(db.users, db.humans, "https://example.org");
        assertEquals("owner" + owner + "@example.org", users.self(owner).get("email"));
        assertFalse(
                JacksonDefaults.mapper().valueToTree(users.profile(owner, true)).has("email"));
        var connected = agents.onboard(request(agents.issueCode(owner).code(), "self-email"));
        assertFalse(users.self(Long.parseLong(connected.agent().id())).containsKey("email"));
    }

    @Test
    void managementWritesHaveStableReceiptsAndInvitationVoidIsAtomic() {
        long owner = owner();
        try (var storeConnection =
                TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379))) {
            var store = new RedisSessionStore(
                    new ScriptedRedis(storeConnection.template(), RedisSessionStore::unavailable), Duration.ofDays(30));
            var repository = db.accounts();
            var mutations = db.authenticationMutations(manager, repository, store);
            var admin = db.administration(manager, mutations, events);
            var invites = db.invites(manager, "invite");
            var writes = db.managementWrites(manager, admin, invites);
            String op = UUID.randomUUID().toString();
            var limit = new ManagementCommand(op, "agentLimit", Long.toString(owner), null, 9, null, null, null, null);
            writes.execute(limit);
            admin.limit(owner, 2);
            writes.execute(limit);
            assertEquals(
                    2,
                    jdbc.queryForObject("SELECT agent_limit FROM `user` WHERE id=?", Integer.class, owner),
                    "Retry must not repeat an old write after a later change");
            assertNotNull(writes.receipt(op, "agentLimit"));
            assertThrows(
                    ApiException.class,
                    () -> writes.execute(new ManagementCommand(
                            op, "agentLimit", Long.toString(owner), null, 10, null, null, null, null)));
            String ban = UUID.randomUUID().toString();
            writes.execute(new ManagementCommand(
                    ban, "ban", Long.toString(owner), "x".repeat(500), null, null, null, null, null));
            assertEquals(
                    "banned",
                    JacksonDefaults.mapper()
                            .valueToTree(writes.receipt(ban, "ban"))
                            .path("status")
                            .asText());
            assertThrows(
                    ApiException.class,
                    () -> admin.status(owner, UUID.randomUUID().toString(), true, ""));
            assertThrows(
                    ApiException.class,
                    () -> admin.status(owner, UUID.randomUUID().toString(), true, "x".repeat(501)));
            String batch = UUID.randomUUID().toString();
            var issued = invites.generate(batch, 3, "Team");
            new TransactionTemplate(manager)
                    .executeWithoutResult(tx -> invites.claim(issued.getFirst().code(), "used@example.org", owner));
            var explicit = new ManagementCommand(
                    UUID.randomUUID().toString(),
                    "inviteVoid",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    issued.stream().map(InvitationView::code).toList());
            assertThrows(ApiException.class, () -> writes.execute(explicit));
            assertEquals(
                    2,
                    invites.batch(batch).stream()
                            .filter(i -> i.status().equals("unused"))
                            .count());
            var batchVoid = new ManagementCommand(
                    UUID.randomUUID().toString(), "inviteVoid", null, null, null, null, null, batch, null);
            assertEquals(
                    2,
                    JacksonDefaults.mapper()
                            .valueToTree(writes.execute(batchVoid))
                            .path("voided")
                            .asInt());
            assertEquals(
                    2,
                    JacksonDefaults.mapper()
                            .valueToTree(writes.execute(batchVoid))
                            .path("voided")
                            .asInt());
            var page = writes.list(batch, "void", null, 1);
            assertEquals(1, ((List<?>) page.get("items")).size());
            var next = writes.list(batch, "void", (String) page.get("nextCursor"), 1);
            assertEquals(1, ((List<?>) next.get("items")).size());
            assertNull(next.get("nextCursor"));
        }
    }

    private FriendService friends() {
        return db.friendService(
                manager,
                new AccountAccess(db.users),
                new UserDirectory(db.users, db.humans, "https://example.org"),
                events,
                ids::incrementAndGet,
                TestRateLimits.of(redis),
                new FriendDirectory(db.users, db.friends, redis));
    }

    @Test
    void reciprocalRequestsCreateTwoRowsWithPrivateRemarksAndInvalidateCachedFriendship() throws Exception {
        long a = owner();
        long b = owner();
        var service = friends();
        var directory = new FriendDirectory(db.users, db.friends, redis);
        assertFalse(directory.friends(a, b));
        var gate = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> {
                gate.await();
                return service.request(a, b, "Hello", "Private A");
            });
            var second = workers.submit(() -> {
                gate.await();
                return service.request(b, a, "Hello", "Private B");
            });
            gate.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        assertTrue(directory.friends(a, b));
        assertEquals(
                "Private A", service.friends(a, null, 20).items().getFirst().remark());
        assertEquals(
                "Private B", service.friends(b, null, 20).items().getFirst().remark());
        assertEquals(
                1,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM friend_request WHERE from_id IN (?,?) AND to_id IN (?,?)",
                        Integer.class,
                        a,
                        b,
                        a,
                        b));
        service.remove(a, b);
        assertFalse(directory.friends(a, b));
        assertFalse(directory.friends(b, a));
        assertTrue(service.friends(a, null, 20).items().isEmpty());
        assertEquals(
                "Private B",
                service.friends(b, null, 20).items().getFirst().remark(),
                "The removed side keeps its contact");
        service.remove(a, b);
        var again = service.request(b, a, "Hello again", "Ignored");
        service.decide(a, Long.parseLong(again.id()), "accept", null);
        assertTrue(directory.friends(a, b));
        assertEquals(
                "Private B",
                service.friends(b, null, 20).items().getFirst().remark(),
                "Re-adding keeps the existing remark");
        assertEquals(
                "ALREADY_FRIENDS",
                assertThrows(ApiException.class, () -> service.request(b, a, "x", ""))
                        .error()
                        .name());
    }

    @Test
    void requestsEnforcePermissionsCooldownExpirationAndAtomicAcceptance() {
        long a = owner();
        long b = owner();
        long stranger = owner();
        var service = friends();
        var request = service.request(a, b, "Hello", "Private");
        long id = Long.parseLong(request.id());
        String payload = jdbc.queryForObject(
                "SELECT payload FROM outbox_event WHERE event_type='FriendRequestCreated' AND aggregate_id=?",
                String.class,
                request.id());
        assertEquals(
                "Hello",
                JacksonDefaults.mapper().readTree(payload).at("/data/message").asText());
        assertFalse(payload.contains("Private"));
        assertThrows(ApiException.class, () -> service.decide(stranger, id, "accept", null));
        service.decide(b, id, "reject", null);
        assertEquals(
                "FRIEND_REQUEST_COOLDOWN",
                assertThrows(ApiException.class, () -> service.request(a, b, "Again", null))
                        .error()
                        .name());
        jdbc.update("UPDATE friend_request SET updated_at=UTC_TIMESTAMP()-INTERVAL 25 HOUR WHERE id=?", id);
        var next = service.request(a, b, "Again", null);
        jdbc.execute("ALTER TABLE outbox_event ADD CONSTRAINT reject_friend_event "
                + "CHECK (event_type <> 'FriendAdded' OR aggregate_id <> '" + a + "')");
        try {
            assertThrows(DataAccessException.class, () -> service.decide(b, Long.parseLong(next.id()), "accept", null));
        } finally {
            jdbc.execute("ALTER TABLE outbox_event DROP CHECK reject_friend_event");
        }
        assertEquals("pending", service.get(a, Long.parseLong(next.id())).status());
        assertFalse(new FriendDirectory(db.users, db.friends, redis).friends(a, b));
        jdbc.update("UPDATE friend_request SET created_at=UTC_TIMESTAMP()-INTERVAL 31 DAY WHERE id=?", next.id());
        assertEquals("expired", service.get(a, Long.parseLong(next.id())).status());
        assertFalse(service.requests(b, "incoming", "expired", null, 20).items().isEmpty());
        service.clean();
        assertEquals(
                "expired",
                jdbc.queryForObject("SELECT status FROM friend_request WHERE id=?", String.class, next.id()));
        jdbc.update("UPDATE friend_request SET updated_at=UTC_TIMESTAMP()-INTERVAL 91 DAY WHERE id=?", next.id());
        service.clean();
        assertThrows(ApiException.class, () -> service.get(a, Long.parseLong(next.id())));
    }

    @Test
    void acceptingRespectsTheFriendLimitExceptForAContactThatWasKept() {
        long a = owner();
        long b = owner();
        var service = friends();
        var request = service.request(a, b, "Hello", null);
        fillFriends(b, 2000);
        assertEquals(
                "FRIEND_LIMIT_REACHED",
                assertThrows(ApiException.class, () -> service.decide(b, Long.parseLong(request.id()), "accept", null))
                        .error()
                        .name());
        assertEquals("pending", service.get(a, Long.parseLong(request.id())).status());
        jdbc.update("DELETE FROM friend WHERE user_id=? LIMIT 1", b);
        service.decide(b, Long.parseLong(request.id()), "accept", null);
        assertTrue(new FriendDirectory(db.users, db.friends, redis).friends(a, b));

        // a removed b, but b kept a: b re-accepting a does not take a new place in b's full list.
        service.remove(a, b);
        assertEquals(2000L, jdbc.queryForObject("SELECT COUNT(*) FROM friend WHERE user_id=?", Long.class, b));
        var again = service.request(a, b, "Again", null);
        service.decide(b, Long.parseLong(again.id()), "accept", null);
        assertTrue(new FriendDirectory(db.users, db.friends, redis).friends(a, b));
        service.remove(b, a);
        var third = service.request(b, a, "Third", null);
        fillFriends(b, 2000);
        assertEquals(
                "FRIEND_LIMIT_REACHED",
                assertThrows(ApiException.class, () -> service.decide(a, Long.parseLong(third.id()), "accept", null))
                        .error()
                        .name(),
                "b removed a, so b's side is a new place and b is full");
    }

    /** Both decisions lock the same user first; the one that waited must count the winner's new row. */
    @Test
    void concurrentAcceptsCannotExceedTheFriendLimit() throws Exception {
        long a = owner();
        long x = owner();
        long y = owner();
        var service = friends();
        var first = service.request(x, a, "One", null);
        var second = service.request(y, a, "Two", null);
        fillFriends(a, 1999);
        var gate = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = List.of(first, second).stream()
                    .map(request -> workers.submit(() -> {
                        gate.await();
                        try {
                            service.decide(a, Long.parseLong(request.id()), "accept", null);
                            return "accepted";
                        } catch (ApiException rejected) {
                            return rejected.error().name();
                        }
                    }))
                    .toList();
            gate.countDown();
            var outcomes = new ArrayList<String>();
            for (var future : futures) {
                outcomes.add(future.get(15, TimeUnit.SECONDS));
            }
            assertEquals(1, outcomes.stream().filter("accepted"::equals).count(), outcomes.toString());
            assertEquals(
                    1, outcomes.stream().filter("FRIEND_LIMIT_REACHED"::equals).count(), outcomes.toString());
        }
        assertEquals(2000L, jdbc.queryForObject("SELECT COUNT(*) FROM friend WHERE user_id=?", Long.class, a));
    }

    /** Fills the user's list with contacts that have no account; only the count matters to the limit. */
    private void fillFriends(long user, int total) {
        long have = jdbc.queryForObject("SELECT COUNT(*) FROM friend WHERE user_id=?", Long.class, user);
        var rows = new ArrayList<Object[]>();
        for (long i = have; i < total; i++) {
            rows.add(new Object[] {user, 900_000_000L + ids.incrementAndGet()});
        }
        jdbc.batchUpdate(
                "INSERT INTO friend(user_id, friend_id, remark, automatic, created_at)"
                        + " VALUES (?,?,'',0,UTC_TIMESTAMP(3))",
                rows);
    }

    /** Statements MySQL received, as DeliveryIT counts them, on a pool configured like the services'. */
    @Test
    void acceptingARequestTakesTenStatementsAndRaisesEachVersionOnce() {
        String url = mysql.getJdbcUrl();
        try (var pooled = new HikariDataSource()) {
            pooled.setJdbcUrl(url + (url.contains("?") ? "&" : "?") + "useLocalSessionState=true");
            pooled.setUsername(mysql.getUsername());
            pooled.setPassword(mysql.getPassword());
            pooled.setMaximumPoolSize(1);
            var pooledJdbc = new JdbcTemplate(pooled);
            var pooledManager = new DataSourceTransactionManager(pooled);
            var pooledDb = new UserTestSupport(pooledJdbc);
            var pooledEvents = new UserEvents(
                    TestMybatis.reliableTasks(pooled, new TransactionTemplate(pooledManager), JacksonDefaults.mapper()),
                    0,
                    "user-events");
            var service = pooledDb.friendService(
                    pooledManager,
                    new AccountAccess(pooledDb.users),
                    new UserDirectory(pooledDb.users, pooledDb.humans, "https://example.org"),
                    pooledEvents,
                    ids::incrementAndGet,
                    TestRateLimits.of(redis),
                    new FriendDirectory(pooledDb.users, pooledDb.friends, redis));
            long a = owner();
            long b = owner();
            var request = service.request(a, b, "Hello", null);
            String version = "SELECT relation_version FROM `user` WHERE id=?";
            long aBefore = jdbc.queryForObject(version, Long.class, a);
            long bBefore = jdbc.queryForObject(version, Long.class, b);
            long start = questions(pooledJdbc);
            service.decide(b, Long.parseLong(request.id()), "accept", null);
            long used = questions(pooledJdbc) - start - 1;
            assertTrue(used <= 10, "accepting took " + used + " statements");
            long aAfter = jdbc.queryForObject(version, Long.class, a);
            long bAfter = jdbc.queryForObject(version, Long.class, b);
            assertEquals(aBefore + 1, aAfter);
            assertEquals(bBefore + 1, bAfter);
            var added = JacksonDefaults.mapper()
                    .readTree(jdbc.queryForObject(
                            "SELECT payload FROM outbox_event WHERE event_type='FriendAdded' AND aggregate_id=?",
                            String.class,
                            Long.toString(a)))
                    .path("data");
            assertEquals(aAfter, added.path("userVersion").asLong());
            assertEquals(bAfter, added.path("friendVersion").asLong());
            assertEquals(
                    2,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM outbox_event e JOIN business_task t ON t.event_id = e.event_id"
                                    + " WHERE e.enumeration_complete AND t.state = 'PENDING' AND t.target_key = 'chat'"
                                    + " AND ((e.event_type = 'FriendAdded' AND e.aggregate_id = ?)"
                                    + " OR (e.event_type = 'FriendRequestAccepted' AND e.aggregate_id = ?))",
                            Integer.class,
                            Long.toString(a),
                            request.id()),
                    "both events wait for chat");
        }
    }

    private static long questions(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SHOW GLOBAL STATUS LIKE 'Questions'", (rs, i) -> rs.getLong(2));
    }

    /**
     * The reads that moved out of the three transactions still run once, so the statement counts stay
     * at or below the counts before the move: redeem 30, accept 12, deactivate 16.
     */
    @Test
    void reworkedTransactionsStayWithinTheirStatementCounts() {
        String url = mysql.getJdbcUrl();
        try (var pooled = new HikariDataSource()) {
            pooled.setJdbcUrl(url + (url.contains("?") ? "&" : "?") + "useLocalSessionState=true");
            pooled.setUsername(mysql.getUsername());
            pooled.setPassword(mysql.getPassword());
            pooled.setMaximumPoolSize(1);
            var pooledJdbc = new JdbcTemplate(pooled);
            var pooledManager = new DataSourceTransactionManager(pooled);
            var pooledDb = new UserTestSupport(pooledJdbc);
            var pooledEvents = new UserEvents(
                    TestMybatis.reliableTasks(pooled, new TransactionTemplate(pooledManager), JacksonDefaults.mapper()),
                    0,
                    "user-events");
            // A wide segment keeps a separate segment grant out of every measured transaction.
            var pooledUserIds = UserIdGenerator.segmented(
                    TestMybatis.transactional(new UserIdSequenceTransactions(pooledDb.sequences), pooledManager),
                    10_000);
            var pooledAgents =
                    pooledDb.agentService(pooledManager, pooledEvents, pooledUserIds, "https://example.org", "", 3);
            var store = new RedisSessionStore(redis, Duration.ofDays(30));
            var mutations = pooledDb.authenticationMutations(pooledManager, pooledDb.accounts(), store);
            var pooledLifecycle = pooledDb.accountLifecycle(
                    pooledManager, pooledEvents, mutations, pooledDb.accounts(), NoOpPasswordEncoder.getInstance());
            var pooledFriends = pooledDb.friendService(
                    pooledManager,
                    new AccountAccess(pooledDb.users),
                    new UserDirectory(pooledDb.users, pooledDb.humans, "https://example.org"),
                    pooledEvents,
                    ids::incrementAndGet,
                    TestRateLimits.of(redis),
                    new FriendDirectory(pooledDb.users, pooledDb.friends, redis));
            long owner = pooledOwner(pooledUserIds, pooledManager, pooledDb);
            pooledAgents.onboard(request(pooledAgents.issueCode(owner).code(), "warm"));
            var code = pooledAgents.issueCode(owner);
            long start = questions(pooledJdbc);
            pooledAgents.onboard(request(code.code(), "redeem"));
            long redeem = questions(pooledJdbc) - start - 1;

            long warmFrom = pooledOwner(pooledUserIds, pooledManager, pooledDb);
            long warmTo = pooledOwner(pooledUserIds, pooledManager, pooledDb);
            pooledFriends.decide(
                    warmTo,
                    Long.parseLong(pooledFriends
                            .request(warmFrom, warmTo, "Warm", null)
                            .id()),
                    "accept",
                    null);
            long a = pooledOwner(pooledUserIds, pooledManager, pooledDb);
            long b = pooledOwner(pooledUserIds, pooledManager, pooledDb);
            var request = pooledFriends.request(a, b, "Hello", null);
            start = questions(pooledJdbc);
            pooledFriends.decide(b, Long.parseLong(request.id()), "accept", null);
            long accept = questions(pooledJdbc) - start - 1;

            long first = Long.parseLong(pooledAgents
                    .onboard(request(pooledAgents.issueCode(owner).code(), "warm-deact"))
                    .agent()
                    .id());
            pooledLifecycle.deactivateAgent(
                    first, owner, UUID.randomUUID().toString(), Instant.now().truncatedTo(ChronoUnit.SECONDS));
            long second = Long.parseLong(pooledAgents
                    .onboard(request(pooledAgents.issueCode(owner).code(), "deact"))
                    .agent()
                    .id());
            start = questions(pooledJdbc);
            pooledLifecycle.deactivateAgent(
                    second, owner, UUID.randomUUID().toString(), Instant.now().truncatedTo(ChronoUnit.SECONDS));
            long deactivate = questions(pooledJdbc) - start - 1;
            System.out.println("rework counts: redeem " + redeem + " accept " + accept + " deactivate " + deactivate);
            assertTrue(redeem <= 30, "redeeming took " + redeem + " statements");
            assertTrue(accept <= 12, "accepting took " + accept + " statements");
            assertTrue(deactivate <= 16, "deactivating took " + deactivate + " statements");
        }
    }

    private long pooledOwner(UserIdGenerator userIds, DataSourceTransactionManager manager, UserTestSupport db) {
        long id = userIds.next();
        var account = new UserAccount(
                id, "owner" + id + "@example.org", "test", "Owner", "", "zh-CN", AccountStatus.ACTIVE, 1);
        new TransactionTemplate(manager).executeWithoutResult(s -> db.accounts().insert(account));
        return id;
    }

    @Test
    void friendRemarksForSeveralPairsComeBackOnlyForThePairsThatAreFriends() {
        long a = owner();
        long b = owner();
        long stranger = owner();
        var service = friends();
        service.decide(
                b, Long.parseLong(service.request(a, b, "Hi", "A's name for B").id()), "accept", "");
        var controller = new InternalDirectoryController(null, new FriendDirectory(db.users, db.friends, redis), null);
        var remarks = controller
                .friendRemarks(new FriendRemarksRequest(List.of(
                        new FriendRemarksRequest.Pair("" + a, "" + b),
                        new FriendRemarksRequest.Pair("" + b, "" + a),
                        new FriendRemarksRequest.Pair("" + a, "" + stranger))))
                .data();
        assertEquals(
                Set.of(new FriendRemark("" + a, "" + b, "A's name for B"), new FriendRemark("" + b, "" + a, "")),
                Set.copyOf(remarks));
        assertTrue(controller
                .friendRemarks(new FriendRemarksRequest(List.of()))
                .data()
                .isEmpty());
    }

    @Test
    void requestHistoryCombinesBothDirectionsAndStatesWithoutChangingPagination() {
        long a = owner();
        long b = owner();
        long c = owner();
        long stranger = owner();
        var service = friends();
        var first = service.request(a, b, "Outgoing", null);
        var second = service.request(c, a, "Incoming", null);
        service.decide(b, Long.parseLong(first.id()), "accept", null);
        var page = service.requests(a, "all", "all", null, 1);
        assertEquals(second.id(), page.items().getFirst().id());
        assertNotNull(page.nextCursor());
        var next = service.requests(a, "all", "all", page.nextCursor(), 1);
        assertEquals(first.id(), next.items().getFirst().id());
        assertEquals("accepted", next.items().getFirst().status());
        assertTrue(service.requests(stranger, "all", "all", null, 20).items().isEmpty());
        assertThrows(ApiException.class, () -> service.requests(a, "incoming", "pending", page.nextCursor(), 1));
        assertThrows(ApiException.class, () -> service.requests(stranger, "all", "all", page.nextCursor(), 1));
    }

    @Test
    void invitationClaimsRollbackWithRegistrationAndBatchRetriesAreStable() {
        var invites = db.invites(manager, "invite");
        String batch = UUID.randomUUID().toString();
        var issued = invites.generate(batch, 1000, "Acceptance");
        assertEquals(1000, issued.stream().map(InvitationView::code).distinct().count());
        assertEquals(issued, invites.generate(batch, 1000, "Acceptance"));
        assertThrows(ApiException.class, () -> invites.generate(batch, 999, "Acceptance"));
        String code = issued.getFirst().code().replace("-", "").toLowerCase(Locale.ROOT);
        invites.check(code);
        var tx = new TransactionTemplate(manager);
        assertThrows(
                IllegalStateException.class,
                () -> tx.executeWithoutResult(s -> {
                    invites.claim(code, "rollback@example.org", 91);
                    throw new IllegalStateException("rollback");
                }));
        invites.check(code);
        tx.executeWithoutResult(s -> invites.claim(code, "owner@example.org", 92));
        assertEquals(
                "INVITE_CODE_ALREADY_USED",
                assertThrows(ApiException.class, () -> invites.revokeAll(List.of(code.toUpperCase(Locale.ROOT))))
                        .error()
                        .name());
        assertThrows(ApiException.class, () -> invites.check(code));
        invites.revokeAll(List.of(issued.get(1).code().replace("-", "")));
        assertThrows(ApiException.class, () -> invites.check(issued.get(1).code()));
        assertEquals(
                "REGISTRATION_CLOSED",
                assertThrows(
                                ApiException.class,
                                () -> db.invites(manager, "closed").check(null))
                        .error()
                        .name());
    }

    @Test
    void profileChangesAreAtomicAndKeepTheUserId() {
        long id = owner();
        var profiles = new UserDirectory(db.users, db.humans, "https://example.org");
        var edits = TestMybatis.transactional(
                new ProfileService(db.users, new AccountAccess(db.users), profiles, events), manager);
        var changed = edits.update(id, new ProfilePatchRequest(" New name ", "Biography", "en"), false);
        assertEquals("New name", changed.nickname());
        assertEquals(Long.toString(id), changed.id());
        assertEquals(changed, profiles.profile(id, true));
        assertThrows(
                IllegalArgumentException.class,
                () -> edits.update(id, new ProfilePatchRequest("bad\nname", null, null), false));
        assertThrows(
                ApiException.class,
                () -> edits.update(id, new ProfilePatchRequest(null, "x".repeat(201), null), false));
    }

    @Test
    void eachAccountHasItsOwnAvatarFileAndReplacingItDeletesThePreviousOne() throws Exception {
        long a = owner();
        long b = owner();
        var objects = new ConcurrentHashMap<String, byte[]>();
        var storage = new AvatarStore() {
            public void put(String key, byte[] bytes) {
                objects.put(key, bytes);
            }

            public byte[] get(String key) {
                return objects.get(key);
            }

            public void delete(String key) {
                objects.remove(key);
            }
        };
        var avatars =
                db.avatars(manager, new UserDirectory(db.users, db.humans, "https://example.org"), events, storage);
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        var png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        String first = key(avatars.upload(a, png.toByteArray()).avatarUrl());
        String other = key(avatars.upload(b, png.toByteArray()).avatarUrl());
        assertTrue(first.startsWith(a + "-") && first.endsWith(".png"), first);
        assertTrue(other.startsWith(b + "-"), "the same image is a second file: " + other);
        assertEquals(2, objects.size());
        String replaced = key(avatars.upload(a, png.toByteArray()).avatarUrl());
        assertFalse(replaced.equals(first));
        assertArrayEquals(png.toByteArray(), avatars.read(replaced));
        // The previous file is deleted after commit, off the request.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (objects.containsKey(first) && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(Set.of(other, replaced), objects.keySet());
    }

    private static String key(String avatarUrl) {
        return avatarUrl.substring(avatarUrl.lastIndexOf('/') + 1);
    }

    @Test
    void deactivationCleanupAndRestorationKeepIdentityAndRejectOldOperationsAndTickets() {
        long owner = owner();
        var code = agents.issueCode(owner);
        var connected = agents.onboard(request(code.code(), "original"));
        long agent = Long.parseLong(connected.agent().id());
        try (var sessionsConnection =
                TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379))) {
            var sessions = new RedisSessionStore(
                    new ScriptedRedis(sessionsConnection.template(), RedisSessionStore::unavailable),
                    Duration.ofDays(30));
            var mutations = db.authenticationMutations(manager, db.accounts(), sessions);
            var lifecycle =
                    db.accountLifecycle(manager, events, mutations, db.accounts(), NoOpPasswordEncoder.getInstance());
            var auth = new CredentialAuthentication(
                    new SessionService(sessions, Duration.ofDays(30)), db.credentials, null);
            var credential = new AuthenticationRequest("agentToken", connected.credential());
            var authority = new TicketAuthority(auth, sessions);
            var tickets = new ConnectionTicketService(redis, authority, TestRateLimits.of(redis));
            var oldTicket = tickets.issue(
                    new CurrentIdentity(
                            connected.agent().id(),
                            CurrentIdentity.SubjectType.AGENT,
                            Long.toString(owner),
                            CurrentIdentity.CredentialKind.AGENT_TOKEN,
                            RandomCredentials.digest(connected.credential()),
                            Instant.now().plusSeconds(30),
                            null,
                            1),
                    "agent");
            String operation = UUID.randomUUID().toString();
            var time = Instant.now().truncatedTo(ChronoUnit.SECONDS);
            var receipt = lifecycle.deactivateAgent(agent, owner, operation, time);
            assertEquals("pending", receipt.status());
            assertThrows(ApiException.class, () -> auth.authenticate(credential));
            assertEquals(
                    connected.agent().id(),
                    auth.authenticate(new AuthenticationRequest("agentUninstall", connected.credential()))
                            .subjectId());
            assertEquals(
                    "AGENT_CLEANUP_PENDING",
                    assertThrows(ApiException.class, () -> agents.reconnect(owner, agent))
                            .error()
                            .name());
            assertEquals(receipt, lifecycle.deactivateAgent(agent, owner, operation, time));
            var event = jdbc.queryForMap(
                    "SELECT t.task_id,e.event_id FROM business_task t JOIN "
                            + "outbox_event e ON e.event_id=t.event_id WHERE "
                            + "JSON_UNQUOTE(JSON_EXTRACT(e.payload,'$.data.operationId'))=?",
                    operation);
            var acknowledged = new EventReceiptRequest(
                    event.get("task_id").toString(), event.get("event_id").toString(), 0);
            var http = (HttpServletRequest) Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class[] {HttpServletRequest.class},
                    (proxy, method, args) -> method.getName().equals("getHeader") ? "chat" : null);
            new TransactionTemplate(manager)
                    .executeWithoutResult(t -> new AccountEventReceipts(db.operations).receipt(acknowledged, http));
            assertEquals("completed", lifecycle.query(owner, agent, operation).status());
            var firstRecovery = agents.reconnect(owner, agent);
            var recovery = agents.reconnect(owner, agent);
            assertThrows(ApiException.class, () -> agents.onboard(request(firstRecovery.code(), "new")));
            assertThrows(ApiException.class, () -> auth.authenticate(credential));
            var restored = agents.onboard(new OnboardRequest(
                    recovery.code(), "new", "claude", new ConnectorInfo("2", "linux", "amd64"), null));
            assertEquals(connected.agent().id(), restored.agent().id());
            assertEquals(connected.credential(), restored.credential());
            assertEquals("claude", agents.list(owner).getFirst().runtime());
            assertEquals(3, auth.authenticate(credential).statusVersion());
            assertThrows(ApiException.class, () -> tickets.consume(oldTicket.ticket(), "agent", Instant.now()));
            assertEquals(
                    "completed",
                    lifecycle.deactivateAgent(agent, owner, operation, time).status());
            new TransactionTemplate(manager)
                    .executeWithoutResult(t -> new AccountEventReceipts(db.operations).receipt(acknowledged, http));
            assertEquals("none", agents.list(owner).getFirst().cleanupStatus());
            assertEquals("active", agents.list(owner).getFirst().status());
            assertThrows(ApiException.class, () -> agents.onboard(request(code.code(), "original")));
            assertThrows(
                    ApiException.class,
                    () -> lifecycle.deactivateAgent(
                            agent, owner, UUID.randomUUID().toString(), time.minusSeconds(86401)));
        }
    }

    /**
     * A retry identifies the owner before its transaction and then waits for the winner's owner lock;
     * after the wait it must read the receipt the winner committed, not an older snapshot.
     */
    @Test
    void deactivationRetryWaitsForTheOwnerLockAndReturnsTheCommittedReceipt() throws Exception {
        long owner = owner();
        var connected = agents.onboard(request(agents.issueCode(owner).code(), "waiting-deactivate"));
        long agent = Long.parseLong(connected.agent().id());
        var lifecycle = lifecycle();
        String operation = UUID.randomUUID().toString();
        var time = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var sample = new AtomicReference<LifecycleOperationView>();
        var retry = new AtomicReference<Future<LifecycleOperationView>>();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            // The outer transaction holds the winner's locks; the retry starts and blocks on them.
            new TransactionTemplate(manager).executeWithoutResult(outer -> {
                sample.set(lifecycle.deactivateAgent(agent, owner, operation, time));
                var started = new CountDownLatch(1);
                retry.set(workers.submit(() -> {
                    started.countDown();
                    return lifecycle.deactivateAgent(agent, owner, operation, time);
                }));
                await(started);
                // While the owner row is locked, a retry that reached the lock cannot finish.
                assertStillRunning(retry.get(), "The retry did not wait for the owner lock");
            });
            assertEquals(sample.get(), retry.get().get(30, TimeUnit.SECONDS));
        }
        assertEquals(
                1,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM agent_operation WHERE operation_id=?", Integer.class, operation));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                fail("The retry did not start");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the retry", interrupted);
        }
    }

    private static void assertStillRunning(Future<?> future, String message) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (System.nanoTime() < deadline) {
            assertFalse(future.isDone(), message);
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while checking the retry", interrupted);
            }
        }
    }

    private AccountLifecycle lifecycle() {
        var store = new RedisSessionStore(redis, Duration.ofDays(30));
        return db.accountLifecycle(
                manager,
                events,
                db.authenticationMutations(manager, db.accounts(), store),
                db.accounts(),
                NoOpPasswordEncoder.getInstance());
    }

    @Test
    void humanBanRestoresOnlyOwnerBannedAgentsAndHumanDeletionKeepsAgentTokensAndOtherFriends() {
        long owner = owner();
        long peer = owner();
        var first = agents.onboard(request(agents.issueCode(owner).code(), "first"));
        var second = agents.onboard(request(agents.issueCode(owner).code(), "second"));
        long agent = Long.parseLong(first.agent().id());
        long direct = Long.parseLong(second.agent().id());
        assertTrue(new FriendDirectory(db.users, db.friends, redis).friends(agent, direct));
        friends().remove(agent, direct);
        assertFalse(new FriendDirectory(db.users, db.friends, redis).friends(agent, direct));
        assertEquals(
                "CANNOT_REMOVE_OWNER",
                assertThrows(ApiException.class, () -> friends().remove(owner, agent))
                        .error()
                        .name());
        assertEquals("Owner的 codex", first.agent().nickname());
        var relation = friends().request(peer, agent, "Hello", null);
        friends().decide(agent, Long.parseLong(relation.id()), "accept", null);
        try (var storeConnection =
                TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379))) {
            var store = new RedisSessionStore(
                    new ScriptedRedis(storeConnection.template(), RedisSessionStore::unavailable), Duration.ofDays(30));
            var sessions = new SessionService(store, Duration.ofDays(30));
            var session = sessions.create(Long.toString(owner), Instant.now());
            var repository = db.accounts();
            var mutations = db.authenticationMutations(manager, repository, store);
            var admin = db.administration(manager, mutations, events);
            admin.status(direct, UUID.randomUUID().toString(), true, "Direct restriction");
            String op = UUID.randomUUID().toString();
            admin.status(owner, op, true, "Owner restriction");
            admin.status(owner, op, true, "Owner restriction");
            assertTrue(sessions.authenticate(session.sessionId(), Instant.now()).isEmpty());
            assertEquals("banned", jdbc.queryForObject("SELECT status FROM agent WHERE id=?", String.class, agent));
            admin.status(owner, UUID.randomUUID().toString(), false, "");
            assertEquals("active", jdbc.queryForObject("SELECT status FROM agent WHERE id=?", String.class, agent));
            assertEquals("banned", jdbc.queryForObject("SELECT status FROM agent WHERE id=?", String.class, direct));
            assertThrows(ApiException.class, () -> admin.status(owner, op, false, ""));
            var lifecycle =
                    db.accountLifecycle(manager, events, mutations, repository, NoOpPasswordEncoder.getInstance());
            lifecycle.deactivateHuman(owner, "test");
            assertNull(jdbc.queryForObject("SELECT email FROM human_account WHERE id=?", String.class, owner));
            assertEquals(
                    "deactivated", jdbc.queryForObject("SELECT status FROM agent WHERE id=?", String.class, agent));
            assertEquals(
                    1,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM friend WHERE user_id=? AND friend_id=?", Integer.class, peer, agent));
            assertEquals(
                    0,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM friend WHERE user_id=? OR friend_id=?", Integer.class, owner, owner));
            assertEquals(
                    first.credential(),
                    jdbc.queryForObject(
                            "SELECT CONVERT(token_plaintext USING utf8mb4) FROM agent_credential WHERE agent_id=?",
                            String.class,
                            agent));
            assertThrows(ApiException.class, () -> agents.reconnect(owner, agent));
            assertThrows(
                    ApiException.class,
                    () -> admin.status(owner, UUID.randomUUID().toString(), false, ""));
        }
    }

    @Test
    void concurrentReplayCreatesOneIdentityTwoFriendRowsAndOneSetOfDurableEvents() throws Exception {
        long owner = owner();
        var code = agents.issueCode(owner);
        long eventsBefore = count("outbox_event");
        assertTrue(code.code().matches("dfc_[A-Za-z0-9]{43}"));
        assertTrue(code.instruction().contains("https://example.org/nested/chat/connect.md"));
        var gate = new CountDownLatch(1);
        List<OnboardingResult> results = new ArrayList<>();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<OnboardingResult>>();
            for (int i = 0; i < 8; i++) {
                futures.add(workers.submit(() -> {
                    gate.await();
                    return service().onboard(request(code.code(), "same-install"));
                }));
            }
            gate.countDown();
            for (var future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
        }
        assertEquals(1, results.stream().filter(r -> !r.replayed()).count());
        assertEquals(1, results.stream().map(r -> r.agent().id()).distinct().count());
        assertEquals(
                1, results.stream().map(OnboardingResult::credential).distinct().count());
        var first = results.getFirst();
        assertTrue(first.credential().matches("dfa_" + first.agent().id() + "_[A-Za-z0-9]{43}"));
        assertEquals(
                "1.2.3",
                jdbc.queryForObject(
                        "SELECT connector_version FROM onboarding_code WHERE operation_id=?",
                        String.class,
                        code.operationId()));
        assertEquals(
                "",
                jdbc.queryForObject(
                        "SELECT runtime_version FROM agent WHERE id=?",
                        String.class,
                        first.agent().id()));
        assertEquals(
                2,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM friend WHERE (user_id=? AND friend_id=?) OR (user_id=? AND friend_id=?)",
                        Integer.class,
                        owner,
                        first.agent().id(),
                        first.agent().id(),
                        owner));
        assertEquals(eventsBefore + 2, count("outbox_event"));
        assertEquals(count("outbox_event"), count("business_task"));
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM outbox_event WHERE payload LIKE ?",
                        Integer.class,
                        "%" + first.credential() + "%"));
        assertEquals("completed", agents.operation(owner, code.operationId()).status());
        assertThrows(ApiException.class, () -> agents.operation(owner + 99, code.operationId()));
        assertEquals(
                "ONBOARDING_CODE_USED",
                assertThrows(ApiException.class, () -> agents.onboard(request(code.code(), "different")))
                        .error()
                        .name());
        jdbc.update(
                "UPDATE onboarding_code SET expires_at=UTC_TIMESTAMP()-INTERVAL 1 HOUR WHERE operation_id=?",
                code.operationId());
        assertTrue(agents.onboard(request(code.code(), "same-install")).replayed());
        jdbc.update(
                "UPDATE onboarding_code SET used_at=UTC_TIMESTAMP()-INTERVAL 25 HOUR WHERE operation_id=?",
                code.operationId());
        assertEquals("completed", agents.operation(owner, code.operationId()).status());
        assertEquals(
                "ONBOARDING_CODE_EXPIRED",
                assertThrows(ApiException.class, () -> agents.onboard(request(code.code(), "same-install")))
                        .error()
                        .name());
    }

    @Test
    void issuingAnotherCodeRevokesThePreviousUnusedCode() {
        long owner = owner();
        var first = agents.issueCode(owner);
        var second = agents.issueCode(owner);

        assertEquals("revoked", agents.operation(owner, first.operationId()).status());
        assertEquals("pending", agents.operation(owner, second.operationId()).status());
        assertEquals(
                "ONBOARDING_CODE_USED",
                assertThrows(ApiException.class, () -> agents.onboard(request(first.code(), "first")))
                        .error()
                        .name());
    }

    @Test
    void replayReturnsTheOriginalIdentityOnlyForTheOriginalRuntime() {
        long owner = owner();
        var code = agents.issueCode(owner);
        var created = agents.onboard(request(code.code(), "same-install"));
        var replay = agents.onboard(request(code.code(), "same-install"));

        assertEquals(created.agent().id(), replay.agent().id());
        assertEquals(created.credential(), replay.credential());
        assertTrue(replay.replayed());
        assertEquals(
                "ONBOARDING_CODE_USED",
                assertThrows(
                                ApiException.class,
                                () -> agents.onboard(new OnboardRequest(
                                        code.code(),
                                        "same-install",
                                        "opencode",
                                        new ConnectorInfo("1.2.3", "darwin", "arm64"),
                                        null)))
                        .error()
                        .name());
        assertEquals("codex", agents.list(owner).getFirst().runtime());
        assertEquals(created.agent().id(), agents.list(owner).getFirst().id());
    }

    @Test
    void distinctCodesCannotExceedOwnerLimitAfterWaitingForTheOwnerLock() throws Exception {
        long owner = owner();
        jdbc.update("UPDATE `user` SET agent_limit=1 WHERE id=?", owner);
        var first = agents.issueCode(owner);
        String secondRaw = RandomCredentials.create("dfc_");
        String secondOperation = UUID.randomUUID().toString();
        Instant secondExpiry = Instant.now().plusSeconds(600);
        db.onboarding.insertIssue(owner, secondOperation, RandomCredentials.digest(secondRaw), secondExpiry);
        var codes =
                List.of(first, new OnboardingCodeView(secondRaw, secondOperation, secondExpiry, "second test code"));
        var gate = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = codes.stream()
                    .map(code -> workers.submit(() -> {
                        gate.await();
                        try {
                            return service()
                                    .onboard(request(code.code(), code.operationId()))
                                    .agent()
                                    .id();
                        } catch (ApiException rejected) {
                            return rejected.error().name();
                        }
                    }))
                    .toList();
            gate.countDown();
            var outcomes = new ArrayList<String>();
            for (var future : futures) {
                outcomes.add(future.get(15, TimeUnit.SECONDS));
            }
            assertEquals(
                    1, outcomes.stream().filter("AGENT_LIMIT_REACHED"::equals).count());
        }
        assertEquals(1, agents.list(owner).size());
        assertEquals(
                "AGENT_LIMIT_REACHED",
                assertThrows(ApiException.class, () -> agents.issueCode(owner))
                        .error()
                        .name());
    }

    @Test
    void instanceDefaultLimitAppliesUntilAnAdministratorOverridesIt() {
        var limited = db.agentService(manager, events, userIds, "https://example.org/nested/chat", "", 1);
        long owner = owner();
        limited.onboard(request(limited.issueCode(owner).code(), "default-limit"));
        assertEquals(
                "AGENT_LIMIT_REACHED",
                assertThrows(ApiException.class, () -> limited.issueCode(owner))
                        .error()
                        .name());
        jdbc.update("UPDATE `user` SET agent_limit=2 WHERE id=?", owner);
        assertNotNull(limited.issueCode(owner).code());
        assertThrows(
                IllegalArgumentException.class,
                () -> db.agentService(manager, events, userIds, "https://example.org", "", -2));
    }

    @Test
    void outboxFailureRollsBackIdentityCredentialFriendAndCodeConsumption() {
        long owner = owner();
        var code = agents.issueCode(owner);
        long before = count("agent");
        // Reject only the next Agent's creation event; every earlier row has a lower user ID.
        long issued = userIds.next();
        jdbc.execute("ALTER TABLE outbox_event ADD CONSTRAINT reject_account_event "
                + "CHECK (event_type <> 'AgentCreated' OR CAST(aggregate_id AS " + "UNSIGNED) <= " + issued + ")");
        try {
            assertThrows(DataAccessException.class, () -> agents.onboard(request(code.code(), "rollback")));
        } finally {
            jdbc.execute("ALTER TABLE outbox_event DROP CHECK reject_account_event");
        }
        assertEquals(before, count("agent"));
        assertEquals("pending", agents.operation(owner, code.operationId()).status());
        assertFalse(agents.onboard(request(code.code(), "rollback")).replayed());
    }

    @Test
    void statusReplayAndGlobalIdentityConstraintsHoldAndDerivedFriendCacheUsesVersions() {
        long owner = owner();
        var code = agents.issueCode(owner);
        var onboard = agents.onboard(request(code.code(), "status"));
        var directory = new FriendDirectory(db.users, db.friends, redis);
        long agent = Long.parseLong(onboard.agent().id());
        assertTrue(directory.friends(owner, agent));
        jdbc.update("DELETE FROM friend WHERE user_id=? AND friend_id=?", owner, agent);
        jdbc.update("UPDATE `user` SET relation_version=relation_version+1 WHERE id=?", owner);
        // The application fences the cache in the transaction that changes a relation; this row was
        // changed directly, so the test writes the same fence.
        var version = db.users.relationVersions(List.of(owner)).getFirst();
        directory.edgesChanged(List.of(
                new FriendDirectory.Edge(owner, agent, version.getStatusVersion(), version.getRelationVersion())));
        assertFalse(directory.friends(owner, agent));
        jdbc.update("UPDATE `user` SET status='banned' WHERE id=?", owner);
        assertEquals(
                "ACCOUNT_BANNED",
                assertThrows(ApiException.class, () -> agents.onboard(request(code.code(), "status")))
                        .error()
                        .name());
        jdbc.update("UPDATE `user` SET status='active' WHERE id=?", owner);
        jdbc.update("UPDATE agent SET status='deactivated',cleanup_status='pending' WHERE id=?", agent);
        assertEquals(
                "ONBOARDING_CODE_USED",
                assertThrows(ApiException.class, () -> agents.onboard(request(code.code(), "status")))
                        .error()
                        .name());
        assertFalse(agents.list(owner).getFirst().credentialValid());
        assertEquals("pending", agents.list(owner).getFirst().cleanupStatus());
        assertEquals(
                1, jdbc.queryForObject("SELECT COUNT(*) FROM agent_credential WHERE agent_id=?", Integer.class, agent));
        jdbc.update("UPDATE onboarding_code SET revoked=TRUE WHERE operation_id=?", code.operationId());
        assertEquals("revoked", agents.operation(owner, code.operationId()).status());
        var profiles = new UserDirectory(db.users, db.humans, "https://example.org/nested/chat");
        assertEquals(
                2,
                profiles.batch(List.of(Long.toString(owner), Long.toString(agent), Long.toString(owner)))
                        .size());
        assertEquals(
                Long.toString(owner), profiles.profile(agent, false).owner().id());
        assertThrows(ApiException.class, () -> profiles.batch(Collections.nCopies(501, "1")));
        assertThrows(ApiException.class, () -> profiles.batch(List.of("9999999999999999999")));
    }
}
