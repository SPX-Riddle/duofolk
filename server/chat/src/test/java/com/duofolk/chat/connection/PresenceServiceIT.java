package com.duofolk.chat.connection;

import com.duofolk.chat.messaging.ChatTestSupport;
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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Presence on two replicas sharing one Valkey (09 section 5.7 rule 2): the announced state is in the user's record,
 * and the plan to announce going offline is in a sorted set that any replica claims.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PresenceServiceIT {
    GenericContainer<?> container;
    TestRedis redis;
    AccessCounter counter;
    PresenceRounds rounds;
    ChatTestSupport.Accounts accounts;
    PresenceServiceTest.MutableClock clock;
    /** Every presence frame, as {@code replica:user:state}. */
    final List<String> told = new CopyOnWriteArrayList<>();

    @BeforeAll
    void start() {
        DockerRequirement.check();
        container = IntegrationContainers.valkey();
        container.start();
        redis = TestRedis.connect("redis://" + container.getHost() + ":" + container.getMappedPort(6379));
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
        accounts = new CountedAccounts();
        accounts.add(1, "human", null);
        accounts.add(2, "human", null);
        accounts.friend(1, 2);
        clock = new PresenceServiceTest.MutableClock();
    }

    /** The fake account service: each call is one request to the user service. */
    class CountedAccounts extends ChatTestSupport.Accounts {
        /** One batch request, as the user service answers up to 100 users at once. */
        @Override
        public Map<Long, List<Long>> friendIds(Collection<Long> users) {
            counter.http();
            return super.friendIds(users);
        }
    }

    /** What one step sent, with the serial Valkey round trips among the commands. */
    record Cost(AccessCounter.Counts counts, long valkeyRounds) {
        void report(String operation, int count) {
            System.out.printf(
                    "ACCESS %s %d: MySQL %d, Valkey %d (%d round trips), HTTP %d%n",
                    operation, count, counts.mysql(), counts.valkey(), valkeyRounds, counts.http());
        }
    }

    Cost measure(AccessCounter.Action action) throws Exception {
        long before = rounds.count();
        var counts = counter.during(action);
        return new Cost(counts, rounds.count() - before);
    }

    /** One replica's view of the user's connections and its presence service. */
    class Replica extends ChatTestSupport.Push {
        final String name;
        final PresenceService presence;

        Replica(String name) {
            this.name = name;
            presence = new PresenceService(this, accounts, clock, redis.template());
        }

        @Override
        public void user(long user, Map<String, Object> frame) {
            var data = (Map<?, ?>) frame.get("data");
            told.add(name + ":" + data.get("userId") + ":" + data.get("state"));
        }

        void connect(long user) {
            online.add(user);
            presence.changed(user);
        }

        void disconnect(long user) {
            online.remove(user);
            presence.changed(user);
        }
    }

    @Test
    void reconnectingOnAReplicaThatAnnouncedBeforeStillTellsFriends() {
        var a = new Replica("a");
        var b = new Replica("b");
        a.connect(1);
        b.connect(1);
        assertEquals(List.of("a:1:online"), told);
        // The tab on A closes while B keeps the user online; then the tab on B closes too.
        a.disconnect(1);
        b.disconnect(1);
        clock.millis = 31000;
        b.presence.scan();
        a.presence.scan();
        assertEquals(List.of("a:1:online", "b:1:offline"), told);
        a.connect(1);
        assertEquals(List.of("a:1:online", "b:1:offline", "a:1:online"), told);
    }

    @Test
    void aDisconnectionOnOneReplicaIsAnnouncedByAnother() {
        var a = new Replica("a");
        var b = new Replica("b");
        a.connect(1);
        a.disconnect(1);
        clock.millis = 29_000;
        b.presence.scan();
        assertEquals(List.of("a:1:online"), told, "not before the grace");
        // A stopped meanwhile: its plan is in Valkey, so B carries it out.
        clock.millis = 30_000;
        b.presence.scan();
        assertEquals(List.of("a:1:online", "b:1:offline"), told);
        b.presence.scan();
        a.presence.scan();
        assertEquals(2, told.size());
    }

    @Test
    void reconnectingBeforeTheGraceEndsCancelsTheAnnouncement() {
        var a = new Replica("a");
        var b = new Replica("b");
        a.connect(1);
        a.disconnect(1);
        clock.millis = 20_000;
        b.connect(1);
        clock.millis = 60_000;
        a.presence.scan();
        b.presence.scan();
        assertEquals(List.of("a:1:online"), told);
        assertEquals(0, redis.template().opsForZSet().size(PresenceService.OFFLINE_PLANS));
    }

    @Test
    void replicasScanningTogetherAnnounceEachUserOnce() {
        var a = new Replica("a");
        var b = new Replica("b");
        var users = new ArrayList<Long>();
        for (long user = 10; user < 40; user++) {
            accounts.add(user, "human", null);
            accounts.friend(1, user);
            users.add(user);
            a.connect(user);
            a.disconnect(user);
        }
        told.clear();
        clock.millis = 30_000;
        CompletableFuture.allOf(
                        CompletableFuture.runAsync(a.presence::scan), CompletableFuture.runAsync(b.presence::scan))
                .join();
        for (long user : users) {
            assertEquals(
                    1,
                    told.stream()
                            .filter(frame -> frame.endsWith(":" + user + ":offline"))
                            .count(),
                    "user " + user);
        }
        assertEquals(users.size(), told.size());
    }

    @Test
    void aPlanClaimedByAReplicaThatStoppedComesDueAgain() {
        var a = new Replica("a") {
            @Override
            public java.util.Set<Long> online(java.util.Collection<Long> users) {
                throw new Error("replica a stops while it holds the claim");
            }
        };
        var b = new Replica("b");
        a.connect(1);
        a.disconnect(1);
        clock.millis = 30_000;
        assertThrows(Error.class, a.presence::scan);
        b.presence.scan();
        assertEquals(List.of("a:1:online"), told, "claimed by a");
        clock.millis = 30_000 + PresenceService.CLAIM_MILLIS;
        b.presence.scan();
        assertEquals(List.of("a:1:online", "b:1:offline"), told);
    }

    @Test
    void idleScan() throws Exception {
        var a = new Replica("a");
        a.presence.scan();
        var idle = counter.during(a.presence::scan);
        System.out.printf("ACCESS idle presence scan 1: MySQL %d, Valkey %d, HTTP %d%n", 0, idle.valkey(), 0);
        assertEquals(1, idle.valkey());
        assertTrue(told.isEmpty());
    }

    /** Users who disconnected on A and whose grace ended; each is a friend of users 1 and 2. */
    Cost offlineScan(Replica a, int count, long first) throws Exception {
        for (long user = first; user < first + count; user++) {
            accounts.add(user, "human", null);
            accounts.friend(1, user);
            accounts.friend(2, user);
            a.connect(user);
            a.disconnect(user);
        }
        told.clear();
        clock.millis += PresenceService.GRACE_MILLIS;
        var cost = measure(a.presence::scan);
        cost.report("offline scan", count);
        assertEquals(2 * count, told.size(), told.toString());
        return cost;
    }

    @Test
    void anOfflineScanReadsTheFriendsOfAllItsUsersInOneCall() throws Exception {
        var a = new Replica("a");
        // Loads the scripts, so both measured scans send the same commands.
        offlineScan(a, 1, 50);
        var one = offlineScan(a, 1, 100);
        var twenty = offlineScan(a, 20, 200);
        assertEquals(0, one.counts().mysql() + twenty.counts().mysql());
        assertEquals(1, one.counts().http(), one.toString());
        assertEquals(1, twenty.counts().http(), twenty.toString());
        assertEquals(one.valkeyRounds(), twenty.valkeyRounds(), one + " " + twenty);
    }
}
