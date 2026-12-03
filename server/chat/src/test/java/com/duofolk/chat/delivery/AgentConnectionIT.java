package com.duofolk.chat.delivery;

import com.duofolk.chat.connection.ConnectionContext;
import com.duofolk.chat.connection.RedisConnectionRoutes;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.AccountRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tools.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Taking the Agent's one connection over without a transaction: the newest connection, by when it opened and then
 * by its ID, owns the row and the route whatever order the hellos arrive in, and every other one is closed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentConnectionIT {
    TurnFixture fixture;
    RedisConnectionRoutes routes;
    JsonNode hello;

    @BeforeAll
    void start() throws Exception {
        fixture = new TurnFixture();
        hello = JacksonDefaults.mapper()
                .readTree(Files.readString(Path.of("src/test/resources/fixtures/agent/v1/hello.json")));
    }

    @BeforeEach
    void reset() {
        fixture.reset();
        // The fixture's Agent starts without a connection.
        fixture.jdbc.update("DELETE FROM agent_connection");
        fixture.redis.opsForHash().delete(AccountRecord.key(Long.toString(TurnFixture.AGENT)), "r:connection");
        if (routes != null) {
            routes.close();
        }
        routes = new RedisConnectionRoutes(fixture.redis, fixture.connection.factory());
        routes.start("replica", body -> {});
        fixture.push.routes = routes;
    }

    @AfterAll
    void stop() {
        if (routes != null) {
            routes.close();
        }
        if (fixture != null) {
            fixture.close();
        }
    }

    /**
     * A connection as WebSocketPeer runs it: the hello, then the route, then readiness. A refused hello closes the
     * connection with 4002 before it has a route; its cleanup deletes only its own row.
     */
    void open(ConnectionContext connection) {
        try {
            fixture.events.connected(connection, hello);
        } catch (RedisConnectionRoutes.ReplacedConnection replaced) {
            fixture.push.closed.add(connection.id() + ":4002");
            fixture.events.disconnected(connection);
            return;
        }
        routes.register(connection);
        fixture.events.ready(connection);
    }

    String row() {
        return fixture.jdbc.queryForObject(
                "SELECT connection_id FROM agent_connection WHERE agent_id=?", String.class, TurnFixture.AGENT);
    }

    List<String> routeIds() {
        return routes.routes(TurnFixture.AGENT).stream()
                .map(route -> route.connection())
                .toList();
    }

    @Test
    void aNewerConnectionReplacesTheOlderOne() {
        var old = TurnFixture.context(TurnFixture.AGENT, "old", Instant.now().minusSeconds(5));
        var current = TurnFixture.context(TurnFixture.AGENT, "current", Instant.now());
        open(old);
        open(current);
        assertEquals("current", row());
        assertEquals(List.of("current"), routeIds());
        assertEquals(List.of("old:4002"), fixture.push.closed);
    }

    /** The hello of an older connection arrives after the newer one's: it is refused before its welcome. */
    @Test
    void aLateHelloOfAnOlderConnectionChangesNothing() {
        var old = TurnFixture.context(TurnFixture.AGENT, "old", Instant.now().minusSeconds(5));
        var current = TurnFixture.context(TurnFixture.AGENT, "current", Instant.now());
        open(current);
        assertThrows(RedisConnectionRoutes.ReplacedConnection.class, () -> fixture.events.connected(old, hello));
        assertEquals("current", row());
        assertEquals(List.of("current"), routeIds());
        // Its cleanup leaves the current connection's row alone.
        fixture.events.disconnected(old);
        assertEquals("current", row());
    }

    /** Two connections opened in the same millisecond are ordered by their IDs. */
    @Test
    void connectionsOpenedTogetherAreOrderedByTheirIds() {
        var at = Instant.now();
        open(TurnFixture.context(TurnFixture.AGENT, "b", at));
        open(TurnFixture.context(TurnFixture.AGENT, "a", at));
        assertEquals("b", row());
        assertEquals(List.of("b"), routeIds());
        assertEquals(List.of("a:4002"), fixture.push.closed);
    }

    /**
     * Hellos at almost the same moment, in either order and interleaved anywhere: the row and the route end at the
     * newest connection, and every other one is closed.
     */
    @Test
    void concurrentHellosEndAtTheNewestConnection() throws Exception {
        for (int round = 0; round < 20; round++) {
            reset();
            var base = Instant.now();
            var connections = List.of(
                    TurnFixture.context(TurnFixture.AGENT, "c" + round + "-1", base.minusMillis(2)),
                    TurnFixture.context(TurnFixture.AGENT, "c" + round + "-2", base.minusMillis(1)),
                    TurnFixture.context(TurnFixture.AGENT, "c" + round + "-3", base));
            var go = new CountDownLatch(1);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var done = connections.stream()
                        .map(connection -> pool.submit(() -> {
                            go.await();
                            open(connection);
                            return null;
                        }))
                        .toList();
                go.countDown();
                for (var future : done) {
                    future.get(10, TimeUnit.SECONDS);
                }
            }
            String newest = connections.getLast().id();
            assertEquals(newest, row(), "round " + round);
            assertEquals(List.of(newest), routeIds(), "round " + round);
            for (var connection : connections.subList(0, 2)) {
                assertTrue(
                        fixture.push.closed.contains(connection.id() + ":4002"),
                        "round " + round + " closed " + fixture.push.closed);
            }
        }
    }

    /**
     * The row still names a connection whose route is gone (it expired with its replica, or was cleaned): the new
     * connection takes the row over, and closing the old one finds nothing to close.
     */
    @Test
    void aRowWithoutARouteIsTakenOver() {
        var gone = TurnFixture.context(TurnFixture.AGENT, "gone", Instant.now().minusSeconds(60));
        open(gone);
        routes.remove(gone);
        var current = TurnFixture.context(TurnFixture.AGENT, "current", Instant.now());
        open(current);
        assertEquals("current", row());
        assertEquals(List.of("current"), routeIds());
        assertEquals(List.of("gone:4002"), fixture.push.closed);
    }

    /**
     * A hello raced a newer one past its read of the current connection: the newer connection's readiness closes it
     * (only that one, never itself), and its own readiness finds it is no longer current and closes it too.
     */
    @Test
    void readinessClosesTheConnectionThatLostItsHello() {
        var lost = TurnFixture.context(TurnFixture.AGENT, "lost", Instant.now().minusSeconds(5));
        var current = TurnFixture.context(TurnFixture.AGENT, "current", Instant.now());
        fixture.events.connected(lost, hello);
        // The newer hello read the row before the older one wrote it.
        fixture.jdbc.update("DELETE FROM agent_connection");
        fixture.events.connected(current, hello);
        assertEquals("current", row());
        assertEquals(List.of(), fixture.push.closed);
        routes.register(lost);
        routes.register(current);
        fixture.events.ready(current);
        assertEquals(List.of("lost:4002"), fixture.push.closed);
        assertEquals(List.of("current"), routeIds());
        fixture.events.ready(lost);
        assertEquals(List.of("lost:4002", "lost:4002"), fixture.push.closed);
        assertEquals(List.of("current"), routeIds());
        assertEquals("current", row());
    }
}
