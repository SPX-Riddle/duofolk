package com.duofolk.user;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.account.AccountProfileCache;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.account.VersionedCache;
import com.duofolk.user.agent.AgentDirectory;
import com.duofolk.user.api.AgentSummary;
import com.duofolk.user.api.AuthenticationRequest;
import com.duofolk.user.auth.AccountSessionCoordinator;
import com.duofolk.user.auth.AccountSessionTransactions;
import com.duofolk.user.auth.AuthRateLimits;
import com.duofolk.user.auth.AuthService;
import com.duofolk.user.auth.AuthenticationEntryPoints;
import com.duofolk.user.auth.CredentialAuthentication;
import com.duofolk.user.auth.EmailCodeService;
import com.duofolk.user.auth.RandomCredentials;
import com.duofolk.user.auth.RedisEmailCodeStore;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.auth.SessionRecord;
import com.duofolk.user.auth.SessionService;
import com.duofolk.user.connection.ConnectionTicketService;
import com.duofolk.user.connection.TicketAuthority;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.friend.FriendDirectory;
import com.duofolk.user.mail.DevelopmentMailSender;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Middleware accesses of the operations in 09 section 8.2, as {@link AccessCounter} sees them: every
 * MySQL statement the server executed (including the transaction manager's), every Valkey command a
 * script or pipeline sends, and every HTTP call to another service (none in this module).
 *
 * <p>A pipeline is one round trip and many commands; the tests below assert that a batch read has no
 * SQL on a cache hit and one statement on a miss, whatever the number of IDs, and that its commands
 * are one per cached object.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PerformanceBudgetsIT {
    private static final String HUMAN_USER = "INSERT INTO `user`(id,type,status,nickname,created_at,updated_at) "
            + "VALUES (?,'human','active',?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))";
    private static final String AGENT_USER = "INSERT INTO `user`(id,type,status,nickname,created_at,updated_at) "
            + "VALUES (?,'agent','active','Agent',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))";
    private static final String AGENT = "INSERT INTO agent(id,owner_id,runtime_kind,created_at,updated_at) "
            + "VALUES (?,?,'codex',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))";

    private MySQLContainer<?> mysql;
    private GenericContainer<?> valkey;
    private TestRedis redis;
    private ScriptedRedis scripts;
    private JdbcTemplate jdbc;
    private UserTestSupport db;
    private DataSourceTransactionManager manager;
    private AccessCounter counter;
    private final AtomicLong ids = new AtomicLong(1_000_000);

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql().withDatabaseName("performance");
        valkey = IntegrationContainers.valkey();
        mysql.start();
        valkey.start();
        TestSchema.apply(mysql, "user");
        // One reused connection keeps connection setup out of the counts, as a pooled connection does.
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

    @Test
    void registerStaysWithinItsBudget() throws Exception {
        var auth = auth();
        // A fresh instance pays one five-statement segment grant; after that every registration is free
        // of it. This warm-up also loads the scripts the operation uses.
        register(auth, "203.0.113.1");
        var registered = counter.during(() -> register(auth, "203.0.113." + random()));
        System.out.println("register " + registered);
        assertTrue(registered.mysql() + registered.valkey() <= 14, registered.toString());
        assertEquals(0, registered.http());
    }

    @Test
    void loginStaysWithinItsBudget() throws Exception {
        var auth = auth();
        String email = register(auth, "192.0.2.1");
        auth.entry.login(email, "password123", "198.51.100.1", null);
        var login = counter.during(() -> auth.entry.login(email, "password123", "198.51.100." + random(), null));
        System.out.println("login " + login);
        assertTrue(login.mysql() + login.valkey() <= 7, login.toString());
        assertEquals(0, login.http());
    }

    /** A request the gateway authenticates: the session read, its renewal and the HTTP count are one script. */
    @Test
    void authenticatingAnHttpRequestIsOneValkeyCall() throws Exception {
        var auth = auth();
        var session = auth.sessions.create("" + ids.incrementAndGet(), Instant.now());
        var request = new AuthenticationRequest("humanSession", session.sessionId(), true, true);
        auth.credential.authenticate(new AuthenticationRequest(
                "humanSession",
                auth.sessions.create("" + ids.incrementAndGet(), Instant.now()).sessionId(),
                true,
                true));
        var authentication = counter.during(() -> auth.credential.authenticate(request));
        System.out.println("authenticate " + authentication);
        assertEquals(1, authentication.valkey(), authentication.toString());
        assertEquals(0, authentication.mysql());
    }

    /** Issuing a ticket uses the request's authentication; this service neither authenticates nor rechecks. */
    @Test
    void issuingAWebSocketTicketUsesTheRequestAuthentication() throws Exception {
        var auth = auth();
        var session = auth.sessions.create("" + ids.incrementAndGet(), Instant.now());
        var tickets = new ConnectionTicketService(
                scripts, new TicketAuthority(auth.credential, auth.redisSessions), auth.rates);
        var identity = identity(session);
        tickets.issue(identity(auth.sessions.create("" + ids.incrementAndGet(), Instant.now())), "web");
        var issued = counter.during(() -> tickets.issue(identity, "web"));
        System.out.println("ws ticket " + issued);
        assertEquals(0, issued.mysql(), issued.toString());
        // One rate-limit script and one ticket write; no second authentication and no recheck.
        assertTrue(issued.valkey() <= 2, issued.toString());
    }

    @Test
    void profileBatchReadsTheCacheFirst() throws Exception {
        var users = directory();
        var one = insertUsers(1);
        var many = insertUsers(50);
        var missed = counter.during(
                () -> users.batch(one.stream().map(String::valueOf).toList()));
        var missedMany = counter.during(
                () -> users.batch(many.stream().map(String::valueOf).toList()));
        var hit = counter.during(
                () -> users.batch(one.stream().map(String::valueOf).toList()));
        var hitMany = counter.during(
                () -> users.batch(many.stream().map(String::valueOf).toList()));
        System.out.println(
                "profiles 1 miss " + missed + " 50 miss " + missedMany + " 1 hit " + hit + " 50 hit " + hitMany);
        assertEquals(1, missed.mysql(), "one IN query fills the misses");
        assertEquals(1, missedMany.mysql(), "the fill does not depend on the number of IDs");
        assertEquals(0, hit.mysql(), "a hit reads no SQL");
        assertEquals(0, hitMany.mysql(), "a hit reads no SQL");
        assertEquals(1, hit.valkey());
        assertEquals(50, hitMany.valkey(), "a pipeline of one GET per cached object is one round trip");
        assertEquals(0, hitMany.http());
    }

    @Test
    void friendCheckReadsTheCacheFirst() throws Exception {
        var friends = new FriendDirectory(db.users, db.friends, scripts);
        var pairs = new ArrayList<FriendDirectory.Pair>();
        for (int i = 0; i < 50; i++) {
            var users = insertUsers(2);
            friend(users.get(0), users.get(1));
            friend(users.get(1), users.get(0));
            pairs.add(new FriendDirectory.Pair(users.get(0), users.get(1)));
        }
        var oneMiss = counter.during(() -> friends.check(List.of(pairs.getFirst())));
        var oneHit = counter.during(() -> friends.check(List.of(pairs.getFirst())));
        var manyMiss = counter.during(() -> friends.check(pairs));
        var manyHit = counter.during(() -> friends.check(pairs));
        System.out.println(
                "friends 1 miss " + oneMiss + " 1 hit " + oneHit + " 50 miss " + manyMiss + " 50 hit " + manyHit);
        assertEquals(1, oneMiss.mysql(), "one IN query fills both users");
        assertEquals(1, manyMiss.mysql(), "the fill does not depend on the number of pairs");
        assertEquals(0, oneHit.mysql());
        assertEquals(0, manyHit.mysql());
        assertEquals(2, oneHit.valkey(), "one GET per user in one pipeline");
        assertEquals(100, manyHit.valkey(), "a pipeline of one GET per user is one round trip");
        assertEquals(0, manyHit.http());
        assertTrue(friends.check(pairs).stream().allMatch(FriendDirectory.Check::friends));
    }

    /** The friend lists of 1 and of 20 users: one cache read, and one statement and one fill on a miss. */
    @Test
    void friendListsReadTheCacheFirst() throws Exception {
        var friends = new FriendDirectory(db.users, db.friends, scripts);
        var cursors = new ArrayList<FriendDirectory.Cursor>();
        for (int i = 0; i < 20; i++) {
            var users = insertUsers(3);
            friend(users.get(0), users.get(1));
            friend(users.get(0), users.get(2));
            cursors.add(new FriendDirectory.Cursor(users.get(0), 0));
        }
        var one = List.of(cursors.getFirst());
        var oneMiss = counter.during(() -> friends.lists(one));
        var oneHit = counter.during(() -> friends.lists(one));
        var manyMiss = counter.during(() -> friends.lists(cursors));
        var manyHit = counter.during(() -> friends.lists(cursors));
        System.out.println(
                "friend lists 1 miss " + oneMiss + " 1 hit " + oneHit + " 20 miss " + manyMiss + " 20 hit " + manyHit);
        assertEquals(1, oneMiss.mysql(), "one IN query fills the misses");
        assertEquals(1, manyMiss.mysql(), "the fill does not depend on the number of users");
        assertEquals(3, oneMiss.valkey(), "one read, then the state and the list filled in one round trip");
        assertEquals(0, oneHit.mysql(), "a hit reads no SQL");
        assertEquals(0, manyHit.mysql(), "a hit reads no SQL");
        assertEquals(1, oneHit.valkey(), "one HMGET");
        assertEquals(20, manyHit.valkey(), "a pipeline of one HMGET per user is one round trip");
        var pages = friends.lists(cursors);
        assertEquals(20, pages.size());
        var first = pages.getFirst();
        assertEquals(cursors.getFirst().userId(), first.userId());
        assertEquals(2, first.friendIds().size());
        assertEquals(null, first.next());
        var after = friends.lists(List.of(
                new FriendDirectory.Cursor(first.userId(), first.friendIds().getFirst())));
        assertEquals(List.of(first.friendIds().getLast()), after.getFirst().friendIds());
        var nobody = friends.lists(List.of(new FriendDirectory.Cursor(Long.MAX_VALUE, 0)));
        assertTrue(nobody.getFirst().friendIds().isEmpty());
    }

    @Test
    void agentBatchReadsTheCacheFirst() throws Exception {
        var agents = new AgentDirectory(db.agents, new VersionedCache(scripts));
        var agentIds = insertAgents(20);
        var oneMiss = counter.during(() -> agents.batch(List.of(Long.toString(agentIds.getFirst()))));
        var oneHit = counter.during(() -> agents.batch(List.of(Long.toString(agentIds.getFirst()))));
        var manyMiss = counter.during(
                () -> agents.batch(agentIds.stream().map(String::valueOf).toList()));
        var manyHit = counter.during(
                () -> agents.batch(agentIds.stream().map(String::valueOf).toList()));
        System.out.println(
                "agents 1 miss " + oneMiss + " 1 hit " + oneHit + " 20 miss " + manyMiss + " 20 hit " + manyHit);
        assertEquals(1, oneMiss.mysql(), "one IN query fills the misses");
        assertEquals(1, manyMiss.mysql(), "the fill does not depend on the number of IDs");
        assertEquals(0, oneHit.mysql());
        assertEquals(0, manyHit.mysql());
        assertEquals(20, manyHit.valkey(), "a pipeline of one GET per cached object is one round trip");
        assertEquals(0, manyHit.http());
        List<AgentSummary> summaries =
                agents.batch(agentIds.stream().map(String::valueOf).toList());
        assertEquals(20, summaries.size());
    }

    private record Auth(
            RedisSessionStore redisSessions,
            SessionService sessions,
            AuthRateLimits rates,
            EmailCodeService codes,
            AuthenticationEntryPoints entry,
            CredentialAuthentication credential) {}

    private Auth auth() {
        var redisSessions = new RedisSessionStore(scripts, Duration.ofDays(30));
        var sessions = new SessionService(redisSessions, Duration.ofDays(30));
        var events = new UserEvents(db.tasks(manager, JacksonDefaults.mapper()), 0, "user-events");
        var coordinator = new AccountSessionCoordinator(
                sessions,
                TestMybatis.transactional(
                        new AccountSessionTransactions(db.accounts(), events, db.invites(manager, "open")), manager));
        var codes = new EmailCodeService(new RedisEmailCodeStore(scripts));
        var rates = TestRateLimits.of(scripts);
        var service = new AuthService(
                db.accounts(), codes, NoOpPasswordEncoder.getInstance(), sessions, db.userIds(manager), coordinator);
        var entry = new AuthenticationEntryPoints(
                service, db.accounts(), codes, rates, new DevelopmentMailSender(), (action, ip, token) -> {});
        var credential = new CredentialAuthentication(sessions, db.credentials, rates, null, redisSessions);
        return new Auth(redisSessions, sessions, rates, codes, entry, credential);
    }

    private String register(Auth auth, String ip) {
        String email = "register" + ids.incrementAndGet() + "@example.org";
        String code = auth.codes.issue(email, "register", Instant.now());
        auth.entry.register(email, code, "password123", "Owner", "en", ip);
        return email;
    }

    private UserDirectory directory() {
        return new UserDirectory(
                db.users,
                db.humans,
                "https://example.org",
                "",
                new AccountProfileCache(new VersionedCache(scripts), db.users),
                new VersionedCache(scripts));
    }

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

    private List<Long> insertUsers(int count) {
        var result = new ArrayList<Long>();
        for (int i = 0; i < count; i++) {
            long id = ids.incrementAndGet();
            jdbc.update(HUMAN_USER, id, "User " + id);
            result.add(id);
        }
        return result;
    }

    private List<Long> insertAgents(int count) {
        var owner = insertUsers(1).getFirst();
        jdbc.update(
                "INSERT INTO human_account(id,email,password_hash,created_at,updated_at) "
                        + "VALUES (?,?,'unused',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                owner,
                "owner" + owner + "@example.org");
        var result = new ArrayList<Long>();
        for (int i = 0; i < count; i++) {
            long id = ids.incrementAndGet();
            jdbc.update(AGENT_USER, id);
            jdbc.update(AGENT, id, owner);
            result.add(id);
        }
        return result;
    }

    private void friend(long user, long friend) {
        jdbc.update(
                "INSERT INTO friend(user_id, friend_id, remark, automatic, created_at) "
                        + "VALUES (?,?,'',FALSE,UTC_TIMESTAMP(3))",
                user,
                friend);
    }

    private static int random() {
        return (int) (System.nanoTime() % 250);
    }
}
