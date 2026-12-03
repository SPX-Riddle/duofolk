package com.duofolk.user.friend;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.user.TestRateLimits;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.account.AccountProfileCache;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.account.VersionedCache;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.events.UserEvents;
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

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the friend operations of 09 section 8.2 send from the user service: every MySQL statement the server
 * received (the transaction manager's included) and every Valkey command. The request's authentication is one more
 * Valkey script, counted by {@code PerformanceBudgetsIT}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FriendAccessIT {
    /** 09 section 8.2, sending a friend request, less the authentication of the request. */
    static final int REQUEST_BUDGET = 12 - 1;
    /** 09 section 8.2, accepting a friend request, user side: MySQL statements; the markers are one Valkey trip. */
    static final int ACCEPT_MYSQL_BUDGET = 10;

    private MySQLContainer<?> mysql;
    private GenericContainer<?> valkey;
    private TestRedis redis;
    private JdbcTemplate jdbc;
    private UserTestSupport db;
    private DataSourceTransactionManager manager;
    private AccessCounter counter;
    private FriendService friends;
    private FriendDirectory directory;
    private final AtomicLong ids = new AtomicLong(2_000_000);

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql().withDatabaseName("friends");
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
        var versioned = new VersionedCache(scripts);
        var profiles = new UserDirectory(
                db.users,
                db.humans,
                "https://example.org",
                "",
                new AccountProfileCache(versioned, db.users),
                versioned);
        directory = new FriendDirectory(db.users, db.friends, scripts);
        friends = db.friendService(
                manager,
                new AccountAccess(db.users),
                profiles,
                events,
                ids::incrementAndGet,
                TestRateLimits.of(scripts),
                directory);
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

    private long person() {
        long id = ids.incrementAndGet();
        var account = new UserAccount(
                id, "person" + id + "@example.org", "test", "Person " + id, "", "en", AccountStatus.ACTIVE, 1);
        new TransactionTemplate(manager).executeWithoutResult(s -> db.accounts().insert(account));
        return id;
    }

    private static void report(String operation, int count, AccessCounter.Counts used) {
        System.out.printf(
                "ACCESS %s %d: MySQL %d, Valkey %d, HTTP %d%n",
                operation, count, used.mysql(), used.valkey(), used.http());
    }

    @Test
    void sendingAFriendRequestStaysWithinItsBudget() throws Exception {
        // The first request loads the scripts the operation uses.
        friends.request(person(), person(), "warm", null);
        long from = person();
        long to = person();
        var sent = counter.during(() -> friends.request(from, to, "Hello", "Remark"));
        report("friend request", 1, sent);
        assertEquals(0, sent.http());
        assertTrue(sent.mysql() + sent.valkey() <= REQUEST_BUDGET, sent.toString());
    }

    /** The user side of accepting: one transaction; the chat side is counted by the account event tests. */
    @Test
    void acceptingARequestIsOneTransaction() throws Exception {
        long warmFrom = person();
        long warmTo = person();
        friends.decide(
                warmTo,
                Long.parseLong(friends.request(warmFrom, warmTo, "warm", null).id()),
                "accept",
                null);
        long from = person();
        long to = person();
        long request = Long.parseLong(friends.request(from, to, "Hello", null).id());
        var accepted = counter.during(() -> friends.decide(to, request, "accept", "Friend"));
        report("friend accept (user)", 1, accepted);
        assertEquals(0, accepted.http());
        assertTrue(accepted.mysql() <= ACCEPT_MYSQL_BUDGET, accepted.toString());
        assertEquals(4, accepted.valkey(), "both directions' entries and lists, fenced in one round trip");
    }

    /**
     * Each request carries the other user's profile, read for the whole page at once: the list is one statement,
     * the profiles one batch read of their cache (one Valkey round trip, one command per profile) and, for the
     * profiles not cached yet, one more statement.
     */
    @Test
    void theRequestListCostsTheSameForOneAndTwentyRequests() throws Exception {
        long one = person();
        long sender = person();
        friends.request(sender, one, "Hello", null);
        long twenty = person();
        for (int i = 0; i < 20; i++) {
            friends.request(person(), twenty, "Hello", null);
        }
        var first = counter.during(() -> friends.requests(one, "incoming", "pending", null, 50));
        var many = counter.during(() -> friends.requests(twenty, "incoming", "pending", null, 50));
        report("friend request list (profiles not cached)", 1, first);
        report("friend request list (profiles not cached)", 20, many);
        var cachedFirst = counter.during(() -> friends.requests(one, "incoming", "pending", null, 50));
        var cachedMany = counter.during(() -> friends.requests(twenty, "incoming", "pending", null, 50));
        report("friend request list (profiles cached)", 1, cachedFirst);
        report("friend request list (profiles cached)", 20, cachedMany);
        var listed = friends.requests(one, "incoming", "pending", null, 50).items();
        assertEquals(1, listed.size());
        assertEquals(Long.toString(sender), listed.getFirst().peer().id());
        assertEquals("Person " + sender, listed.getFirst().peer().nickname());
        var page = friends.requests(twenty, "incoming", "pending", null, 50).items();
        assertEquals(20, page.size());
        assertTrue(page.stream().allMatch(r -> r.peer() != null && r.peer().id().equals(r.fromId())));
        // The sender sees the receiver.
        var outgoing = friends.get(sender, Long.parseLong(listed.getFirst().id()));
        assertEquals(Long.toString(one), outgoing.peer().id());
        assertEquals(first.mysql(), many.mysql(), first + " " + many);
        assertEquals(cachedFirst.mysql(), cachedMany.mysql(), cachedFirst + " " + cachedMany);
        assertEquals(1, cachedMany.mysql(), "a cached page costs the list statement only");
        assertEquals(20, cachedMany.valkey(), "one GET per profile in one round trip");
        assertEquals(0, cachedMany.http());
    }

    private void befriend(long a, long b) {
        friends.decide(b, Long.parseLong(friends.request(a, b, "Hello", null).id()), "accept", null);
    }

    private List<Long> friendIds(long user) {
        return directory
                .lists(List.of(new FriendDirectory.Cursor(user, 0)))
                .getFirst()
                .friendIds();
    }

    /**
     * A friendship change fences only the changed friend's field (and the list) of each user, so the other answers
     * of the same users stay cached: no statement, one HMGET per user.
     */
    @Test
    void changingOneFriendshipKeepsTheOtherAnswersCached() throws Exception {
        long a = person();
        long b = person();
        long c = person();
        befriend(a, b);
        befriend(a, c);
        var ab = new FriendDirectory.Pair(a, b);
        var ac = new FriendDirectory.Pair(a, c);
        assertTrue(directory.check(List.of(ab, ac)).stream().allMatch(FriendDirectory.Check::friends));
        assertEquals(2, friendIds(a).size());
        friends.remove(a, b);
        var other = counter.during(() -> assertTrue(directory.friends(a, c)));
        report("friend check after another friendship changed", 1, other);
        assertEquals(0, other.mysql(), other.toString());
        assertEquals(2, other.valkey(), other.toString());
        var changed = counter.during(() -> assertFalse(directory.friends(a, b)));
        report("friend check of the changed friendship", 1, changed);
        assertEquals(1, changed.mysql(), changed.toString());
        assertFalse(directory.friends(b, a), "removal is one-way, but messaging needs both");
        assertEquals(List.of(c), friendIds(a));
        // The remark lives in the remarking user's field only.
        friends.remark(a, c, "Carol");
        assertEquals("Carol", directory.remarks(List.of(ac)).getFirst().remark());
        assertTrue(directory.friends(c, a));
        // A status change retires every field of the user at once.
        jdbc.update("UPDATE `user` SET status='banned', status_version=status_version+1 WHERE id=?", c);
        new TransactionTemplate(manager).executeWithoutResult(s -> directory.statusChanged(List.of(c)));
        assertFalse(directory.friends(a, c));
        assertTrue(friendIds(c).contains(a), "the list is retired too");
    }

    /** A fill that read the database before a change commits after its fence and is rejected. */
    @Test
    void aLateFillCannotReviveARemovedFriendship() throws Exception {
        long a = person();
        long b = person();
        befriend(a, b);
        String version = "SELECT relation_version FROM `user` WHERE id=?";
        long before = jdbc.queryForObject(version, Long.class, a);
        long status = jdbc.queryForObject("SELECT status_version FROM `user` WHERE id=?", Long.class, a);
        friends.remove(a, b);
        assertEquals(before + 1, (long) jdbc.queryForObject(version, Long.class, a));
        // A fill that read the friendship before the removal arrives after the removal's fence.
        new VersionedCache(new ScriptedRedis(redis.template()))
                .fill(
                        FriendDirectory.key(a),
                        Long.toString(b),
                        status,
                        before,
                        java.util.Map.of("friend", true, "remark", ""),
                        java.time.Duration.ofMinutes(1));
        assertFalse(directory.friends(a, b));
    }
}
