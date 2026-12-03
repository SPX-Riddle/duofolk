package com.duofolk.chat.connection;

import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import io.lettuce.core.RedisClient;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedisRoutesIT {
    ConnectionContext context(String id, String replica, long timestamp) {
        return context("1", id, replica, timestamp);
    }

    ConnectionContext context(String user, String id, String replica, long timestamp) {
        return new ConnectionContext(
                id,
                replica,
                new TicketAuthorization(user, UserType.HUMAN, null, "digest", 1, "g", ConnectionChannel.WEB),
                null,
                Instant.ofEpochMilli(timestamp));
    }

    @Test
    void readsManyUsersAtOnceAndDropsRoutesOfStoppedReplicas() {
        DockerRequirement.check();
        try (var redis = IntegrationContainers.valkey()) {
            redis.start();
            String url = "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379);
            try (var a = TestRoutes.connect(url);
                    var b = TestRoutes.connect(url)) {
                a.start("A", v -> {});
                b.start("B", v -> {});
                a.register(context("1", "a1", "A", 1));
                a.register(context("2", "b2", "B", 2));
                a.register(context("2", "a2", "A", 3));
                var routes = a.routes(List.of(1L, 2L, 3L));
                assertEquals(List.of("a1"), connections(routes.get(1L)));
                assertEquals(
                        List.of("a2", "b2"),
                        connections(routes.get(2L)).stream().sorted().toList());
                assertTrue(routes.get(3L).isEmpty());
                var client = RedisClient.create(url);
                try (var conn = client.connect()) {
                    conn.sync().del("chat:instance:B");
                    assertEquals(
                            List.of("a2"), connections(a.routes(List.of(2L)).get(2L)));
                    assertFalse(conn.sync().hexists("user:{2}", "r:b2"), "A stopped replica's route is removed");
                } finally {
                    client.shutdown();
                }
            }
        }
    }

    private static List<String> connections(List<ConnectionRoutes.Route> routes) {
        return routes.stream().map(ConnectionRoutes.Route::connection).toList();
    }

    @Test
    void shardedPubsubRoutesRepairLostKeysAndEnforceGlobalOldestEviction() throws Exception {
        DockerRequirement.check();
        try (var redis = IntegrationContainers.valkey()) {
            redis.start();
            String url = "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379);
            try (var a = TestRoutes.connect(url);
                    var b = TestRoutes.connect(url)) {
                var received = new LinkedBlockingQueue<String>();
                a.start("A", v -> {});
                b.start("B", received::add);
                a.register(context("one", "B", 1));
                a.publish("B", "payload");
                assertEquals("payload", received.poll(5, TimeUnit.SECONDS));
                for (int i = 2; i <= 10; i++) {
                    a.register(context("c" + i, i % 2 == 0 ? "A" : "B", i));
                }
                var removed = b.register(context("c11", "B", 11));
                assertEquals(
                        List.of("one"),
                        removed.stream().map(ConnectionRoutes.Route::connection).toList());
                assertThrows(RedisConnectionRoutes.ReplacedConnection.class, () -> a.register(context("one", "B", 1)));
                assertEquals(10, a.routes(1).size());
                var client = RedisClient.create(url);
                try (var conn = client.connect()) {
                    conn.sync().del("user:{1}");
                    a.register(context("c11", "B", 11));
                    assertEquals(1, a.routes(1).size());
                    conn.sync().del("chat:instance:B");
                    assertTrue(a.routes(1).isEmpty());
                    b.renew("B");
                    b.register(context("c11", "B", 11));
                    assertEquals(1, a.routes(1).size());
                    conn.sync().flushall();
                    a.renew("A");
                    b.renew("B");
                    a.register(context("c11", "B", 11));
                    a.publish("B", "after reset");
                    assertEquals("after reset", received.poll(5, TimeUnit.SECONDS));
                } finally {
                    client.shutdown();
                }
                a.remove(context("obsolete", "B", 1));
                assertEquals(
                        List.of("c11"),
                        a.routes(1).stream()
                                .map(ConnectionRoutes.Route::connection)
                                .toList());
            }
        }
    }

    @Test
    void twoActualWebSocketServersPushAcrossInstancesAfterRouteRepair() throws Exception {
        DockerRequirement.check();
        try (var redis = IntegrationContainers.valkey()) {
            redis.start();
            String url = "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379);
            try (var a = new WebSocketServer(
                            0, "", 20, new WebSocketServerTest.Events(), TestRoutes.connect(url), 128);
                    var b = new WebSocketServer(
                            0, "", 20, new WebSocketServerTest.Events(), TestRoutes.connect(url), 128)) {
                var listener = new WebSocketServerTest.Listener();
                var ws = WebSocketServerTest.open(a.port(), "/ws/web/v1?ticket=cross", listener);
                ws.sendText("{\"type\":\"hello\",\"data\":{}}", true).join();
                listener.next();
                b.user(1, Map.of("type", "cross", "data", Map.of()));
                assertTrue(listener.next().contains("cross"));
                b.users(Map.of(1L, Map.of("type", "batched", "data", Map.of())));
                assertTrue(listener.next().contains("batched"));
                var client = RedisClient.create(url);
                try (var conn = client.connect()) {
                    conn.sync().del("user:{1}");
                } finally {
                    client.shutdown();
                }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (b.connections(1).isEmpty() && System.nanoTime() < deadline) {
                    Thread.sleep(100);
                }
                assertFalse(b.connections(1).isEmpty());
                b.user(1, Map.of("type", "repaired", "data", Map.of()));
                assertTrue(listener.next().contains("repaired"));
                ws.sendClose(1000, "done").join();
            }
        }
    }
}
