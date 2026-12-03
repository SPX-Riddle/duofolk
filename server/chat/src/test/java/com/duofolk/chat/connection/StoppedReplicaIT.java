package com.duofolk.chat.connection;

import com.duofolk.chat.messaging.ChatTestSupport;
import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.data.redis.core.RedisCallback;
import org.testcontainers.containers.GenericContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A replica that stops without closing its connections (killed, powered off): it plans nothing for their users,
 * so another replica's scan finds the users it stranded once its liveness lapses and announces them offline after
 * the grace, counted from then. Replicas share one Valkey; B's routes and presence use the counted connection.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StoppedReplicaIT {
    static final long FRIEND = 2;
    GenericContainer<?> container;
    String url;
    TestRedis redis;
    AccessCounter counter;
    PresenceRounds rounds;
    ChatTestSupport.Accounts accounts;
    PresenceServiceTest.MutableClock clock;
    /** When the test began; replicas renew on the real clock, so the presence clock starts there too. */
    long start;
    /** Every presence frame, as {@code replica:user:state}. */
    final List<String> told = new CopyOnWriteArrayList<>();

    @BeforeAll
    void startValkey() {
        DockerRequirement.check();
        container = IntegrationContainers.valkey();
        container.start();
        url = "redis://" + container.getHost() + ":" + container.getMappedPort(6379);
        redis = TestRedis.connect(url);
        counter = new AccessCounter().count(redis);
        rounds = PresenceRounds.on(redis);
    }

    @AfterAll
    void stop() {
        if (redis != null) {
            redis.close();
            container.stop();
        }
    }

    @BeforeEach
    void reset() {
        redis.template().execute((RedisCallback<Object>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
        told.clear();
        accounts = new ChatTestSupport.Accounts();
        accounts.add(FRIEND, "human", null);
        clock = new PresenceServiceTest.MutableClock();
        start = System.currentTimeMillis();
        clock.millis = start;
    }

    /** One replica: its routes, a push that reads them as {@link WebSocketServer} does, and its presence service. */
    class Replica extends ChatTestSupport.Push {
        final String name;
        final RedisConnectionRoutes routes;
        final PresenceService presence;

        Replica(String name, boolean counted) {
            this.name = name;
            routes = counted
                    ? new RedisConnectionRoutes(redis.template(), redis.factory(), Duration.ZERO)
                    : TestRoutes.connect(url);
            routes.start(name, body -> {});
            presence = new PresenceService(this, accounts, clock, redis.template());
        }

        @Override
        public void user(long user, Map<String, Object> frame) {
            var data = (Map<?, ?>) frame.get("data");
            told.add(name + ":" + data.get("userId") + ":" + data.get("state"));
        }

        @Override
        public boolean online(long user) {
            return online(List.of(user)).contains(user);
        }

        @Override
        public Set<Long> online(Collection<Long> users) {
            var result = new HashSet<Long>();
            routes.routes(users).forEach((user, list) -> {
                if (!list.isEmpty()) {
                    result.add(user);
                }
            });
            return result;
        }

        @Override
        public Map<String, Set<Long>> stranded(Collection<String> replicas) {
            return routes.stranded(replicas);
        }

        @Override
        public void forget(Collection<String> replicas) {
            routes.forget(replicas);
        }

        /** A connection of a friend of {@link #FRIEND}, registered and announced. */
        void connect(long user) {
            accounts.add(user, "human", null);
            accounts.friend(user, FRIEND);
            routes.register(context(user, name + user));
            presence.changed(user);
        }

        /** The process is gone: its connections close without cleanup and its liveness key expires. */
        void kill() {
            redis.template().delete(RedisConnectionRoutes.instance(name));
        }
    }

    static ConnectionContext context(long user, String connection) {
        return new ConnectionContext(
                connection,
                connection.replaceAll("[0-9]+$", ""),
                new TicketAuthorization(
                        Long.toString(user), UserType.HUMAN, null, "digest", 1, "g", ConnectionChannel.WEB),
                null,
                Instant.now());
    }

    /** The scan on B at this many milliseconds after the start. */
    void scanAt(Replica b, long millis) {
        clock.millis = start + millis;
        b.presence.scan();
    }

    Set<String> plans() {
        return redis.template().opsForZSet().range(PresenceService.OFFLINE_PLANS, 0, -1);
    }

    @Test
    void theUsersOfAStoppedReplicaAreAnnouncedOfflineOnceAfterTheGrace() {
        var a = new Replica("a", false);
        var b = new Replica("b", true);
        a.connect(10);
        assertEquals(List.of("a:10:online"), told);
        a.kill();
        scanAt(b, 29_000);
        assertEquals(Set.of("r:a", "r:b"), plans(), "the replica's plan is due when its key would expire");
        // A renewed within a second of the start; its plan is due 30 seconds after that.
        scanAt(b, 31_000);
        assertEquals(Set.of("10", "r:b"), plans(), "found at 31 s; the grace counts from now");
        assertFalse(redis.template().hasKey(RedisConnectionRoutes.routeList("a")));
        assertFalse(redis.template().opsForHash().hasKey("user:{10}", "r:a10"), "the stale route is removed");
        scanAt(b, 60_000);
        assertEquals(List.of("a:10:online"), told, "not before the grace");
        scanAt(b, 61_000);
        assertEquals(List.of("a:10:online", "b:10:offline"), told);
        scanAt(b, 62_000);
        scanAt(b, 200_000);
        assertEquals(2, told.size(), "once");
    }

    @Test
    void reconnectingToAnotherReplicaWithinTheGraceTellsNobody() {
        var a = new Replica("a", false);
        var b = new Replica("b", true);
        a.connect(10);
        a.connect(11);
        b.connect(11);
        a.kill();
        scanAt(b, 31_000);
        assertEquals(Set.of("10", "r:b"), plans(), "11 still has a connection on B");
        clock.millis = start + 45_000;
        b.connect(10);
        scanAt(b, 61_000);
        scanAt(b, 200_000);
        assertEquals(List.of("a:10:online", "a:11:online"), told);
        assertEquals(Set.of("r:b"), plans());
    }

    /** A renewal that is late, or a scanner clock ahead, is judged by the liveness key, as routes are. */
    @Test
    void aReplicaThatIsOnlySlowKeepsItsUsersOnline() {
        var a = new Replica("a", false);
        var b = new Replica("b", true);
        a.connect(10);
        scanAt(b, 31_000);
        assertEquals(Set.of("r:a", "r:b"), plans(), "A's key still exists, so nothing is planned for its users");
        assertTrue(redis.template().opsForHash().hasKey("user:{10}", "r:a10"));
        a.routes.renew("a");
        scanAt(b, 61_000);
        scanAt(b, 200_000);
        assertEquals(List.of("a:10:online"), told);
        assertTrue(b.online(10));
        assertTrue(redis.template().hasKey(RedisConnectionRoutes.routeList("a")));
    }

    /** The plans for 1 and for 10 stranded users take the same round trips; one command plans all of them. */
    @Test
    void theUsersOfAStoppedReplicaArePlannedTogether() throws Exception {
        var b = new Replica("b", true);
        // Loads the scripts, so both measured scans send the same commands.
        stranded(b, "w", 1, 100, 31_000);
        var one = stranded(b, "x", 1, 200, 32_000);
        var ten = stranded(b, "y", 10, 300, 33_000);
        assertEquals(one.valkeyRounds(), ten.valkeyRounds(), one + " " + ten);
        assertEquals(
                0,
                one.counts().mysql()
                        + ten.counts().mysql()
                        + one.counts().http()
                        + ten.counts().http());
        var plans = plans();
        for (long user = 300; user < 310; user++) {
            assertTrue(plans.contains(Long.toString(user)), "user " + user);
        }
    }

    PresenceServiceIT.Cost stranded(Replica b, String name, int users, long first, long at) throws Exception {
        var a = new Replica(name, false);
        for (long user = first; user < first + users; user++) {
            a.connect(user);
        }
        a.kill();
        clock.millis = start + at;
        long before = rounds.count();
        var counts = counter.during(b.presence::scan);
        var cost = new PresenceServiceIT.Cost(counts, rounds.count() - before);
        cost.report("stopped replica scan", users);
        return cost;
    }
}
