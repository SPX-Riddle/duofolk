package com.duofolk.user.agent;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.TestRateLimits;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserIdGenerator;
import com.duofolk.user.account.UserIdSequenceTransactions;
import com.duofolk.user.account.VersionedCache;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.agent.dto.ConnectorInfo;
import com.duofolk.user.agent.dto.OnboardRequest;
import com.duofolk.user.agent.dto.OnboardingResult;
import com.duofolk.user.api.AuthenticationRequest;
import com.duofolk.user.auth.AgentCredentialCache;
import com.duofolk.user.auth.AuthRateLimits;
import com.duofolk.user.auth.CredentialAuthentication;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.auth.SessionService;
import com.duofolk.user.connection.ConnectionTicketService;
import com.duofolk.user.connection.TicketAuthority;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.friend.FriendDirectory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the Agent operations of 09 section 8.2 send from the user service: every MySQL statement (the transaction
 * manager's included) and every Valkey command. The chat side of a connector's connection is counted by chat.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentAccessIT {
    /** 09 section 8.2, an Agent joining by redeeming its onboarding code. */
    static final int ONBOARD_BUDGET = 21;
    /** 09 section 8.2, issuing a code and revoking the owner's previous unspent code. */
    static final int ISSUE_CODE_BUDGET = 7;

    private MySQLContainer<?> mysql;
    private GenericContainer<?> valkey;
    private TestRedis redis;
    private JdbcTemplate jdbc;
    private UserTestSupport db;
    private DataSourceTransactionManager manager;
    private AccessCounter counter;
    private AgentService agents;
    private AuthRateLimits rates;
    private UserIdGenerator userIds;
    private CredentialAuthentication authentication;
    private ConnectionTicketService tickets;
    private FriendDirectory friends;

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql().withDatabaseName("agents");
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
        var scripts = new ScriptedRedis(redis.template(), RedisSessionStore::unavailable);
        var events = new UserEvents(db.tasks(manager, JacksonDefaults.mapper()), 0, "user-events");
        // A wide segment keeps the segment grant out of every measured onboarding.
        userIds = UserIdGenerator.segmented(
                TestMybatis.transactional(new UserIdSequenceTransactions(db.sequences), manager), 10_000);
        friends = new FriendDirectory(db.users, db.friends, scripts);
        agents = AgentServices.of(db, manager, events, userIds, friends);
        rates = TestRateLimits.of(scripts);
        var store = new RedisSessionStore(scripts, Duration.ofDays(30));
        authentication = new CredentialAuthentication(
                new SessionService(store, Duration.ofDays(30)),
                db.credentials,
                rates,
                new AgentCredentialCache(new VersionedCache(scripts), db.credentials),
                store);
        tickets = new ConnectionTicketService(scripts, new TicketAuthority(authentication, store), rates);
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

    private long owner() {
        long id = userIds.next();
        var account =
                new UserAccount(id, "owner" + id + "@example.org", "test", "Owner", "", "en", AccountStatus.ACTIVE, 1);
        new TransactionTemplate(manager).executeWithoutResult(s -> db.accounts().insert(account));
        return id;
    }

    private OnboardRequest request(String code) {
        return new OnboardRequest(
                code, UUID.randomUUID().toString(), "codex", new ConnectorInfo("1.2.3", "darwin", "arm64"), null);
    }

    /** The onboarding endpoint: the per-IP limit, then the redemption. */
    private OnboardingResult onboard(String code) {
        rates.check("onboard-ip", "198.51.100.7", 60);
        return agents.onboard(request(code));
    }

    private static void report(String operation, int count, AccessCounter.Counts used) {
        System.out.printf(
                "ACCESS %s %d: MySQL %d, Valkey %d, HTTP %d%n",
                operation, count, used.mysql(), used.valkey(), used.http());
    }

    /**
     * A new Agent becomes a friend of its owner and of the owner's other Agents. With no other Agent and with
     * three, the redemption costs the same.
     */
    @Test
    void onboardingCostsTheSameWhateverTheNumberOfTheOwnersAgents() throws Exception {
        onboard(agents.issueCode(owner()).code());
        long alone = owner();
        var first = agents.issueCode(alone).code();
        var one = counter.during(() -> onboard(first));
        report("agent onboard (owner and no other Agent)", 1, one);
        long busy = owner();
        for (int i = 0; i < 3; i++) {
            onboard(agents.issueCode(busy).code());
        }
        var fourth = agents.issueCode(busy).code();
        var many = counter.during(() -> onboard(fourth));
        report("agent onboard (owner and three other Agents)", 4, many);
        long agent = db.agents.listIdsByOwner(busy).getLast();
        assertTrue(friends.friends(busy, agent));
        for (long peer : db.agents.listIdsByOwner(busy)) {
            assertTrue(peer == agent || friends.friends(peer, agent), "the Agents of one owner are friends");
        }
        assertEquals(0, many.http());
        assertEquals(one.mysql(), many.mysql(), one + " " + many);
        // Valkey is two round trips whatever the number of Agents: the limit script, then one pipeline that fences
        // each new friendship in both users' caches and both users' lists, one command per field.
        assertEquals(1 + fences(1), one.valkey(), one.toString());
        assertEquals(1 + fences(4), many.valkey(), many.toString());
        assertTrue(one.mysql() + 2 <= ONBOARD_BUDGET, one.toString());
        assertTrue(many.mysql() + 2 <= ONBOARD_BUDGET, many.toString());
    }

    @Test
    void issuingAnotherOnboardingCodeStaysWithinBudget() throws Exception {
        long owner = owner();
        agents.issueCode(owner);
        var used = counter.during(() -> agents.issueCode(owner));
        report("agent onboarding code issue", 2, used);
        assertEquals(0, used.valkey());
        assertEquals(0, used.http());
        assertTrue(used.mysql() <= ISSUE_CODE_BUDGET, used.toString());
    }

    /** The fence commands for a new Agent with this many friends: two fields per friendship, one list per user. */
    private static int fences(int friends) {
        return 2 * friends + friends + 1;
    }

    /** The user service's part of a connector's connection: the request's authentication and the ticket. */
    @Test
    void aConnectorsTicketIsIssuedAndConsumedWithoutTheDatabase() throws Exception {
        String token = onboard(agents.issueCode(owner()).code()).credential();
        var request = new AuthenticationRequest("agentToken", token, true, true);
        authentication.authenticate(request);
        var authenticated = counter.during(() -> authentication.authenticate(request));
        report("connector request authentication", 1, authenticated);
        var subject = authentication.authenticate(request);
        var identity = new CurrentIdentity(
                subject.subjectId(),
                CurrentIdentity.SubjectType.AGENT,
                subject.ownerId(),
                CurrentIdentity.CredentialKind.AGENT_TOKEN,
                subject.credentialId(),
                Instant.now().plusSeconds(30),
                null,
                subject.statusVersion());
        // A first ticket loads the scripts the operation uses.
        tickets.consume(tickets.issue(identity, "agent").ticket(), "agent", Instant.now());
        var issued = new ConnectionTicketService.IssuedTicket[1];
        var issue = counter.during(() -> issued[0] = tickets.issue(identity, "agent"));
        report("connector ticket issue", 1, issue);
        var consume = counter.during(() -> tickets.consume(issued[0].ticket(), "agent", Instant.now()));
        report("connector ticket consume", 1, consume);
        assertEquals(0, authenticated.mysql() + issue.mysql() + consume.mysql());
    }
}
