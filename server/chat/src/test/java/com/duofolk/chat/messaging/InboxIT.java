package com.duofolk.chat.messaging;

import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.connection.ConnectionRoutes;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.Delayed;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InboxIT {
    GenericContainer<?> valkey;
    TestRedis connection;
    StringRedisTemplate redis;
    final List<ConnectionPush.Delivery> delivered = new CopyOnWriteArrayList<>();
    Inbox inbox;

    @BeforeAll
    void start() {
        DockerRequirement.check();
        valkey = IntegrationContainers.valkey();
        valkey.start();
        connection = TestRedis.connect(url(valkey.getMappedPort(6379)));
        redis = connection.template();
        inbox = new Inbox(redis, recording());
    }

    @AfterAll
    void stop() {
        if (connection != null) {
            connection.close();
        }
        if (valkey != null) {
            valkey.stop();
        }
    }

    @BeforeEach
    void reset() {
        redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
        delivered.clear();
    }

    String url(int port) {
        return "redis://" + valkey.getHost() + ":" + port;
    }

    ConnectionPush recording() {
        return new ChatTestSupport.Push() {
            @Override
            public void deliver(List<Delivery> deliveries) {
                delivered.addAll(deliveries);
            }
        };
    }

    static Inbox.Event event(long user, String kind) {
        return new Inbox.Event(user, ChatValues.map("kind", kind, "conversationId", "7"), Map.of());
    }

    void route(long user, String connection, ConnectionChannel channel) {
        var route = new ConnectionRoutes.Route(connection, "A", 1, channel);
        redis.opsForHash()
                .put(
                        "user:{" + user + "}",
                        "r:" + connection,
                        JacksonDefaults.mapper().writeValueAsString(route));
    }

    List<String> numbers() {
        return delivered.stream()
                .map(d -> ((Map<?, ?>) d.frame().get("data")).get("inboxSeq").toString())
                .toList();
    }

    @Test
    void numbersAreConsecutiveAndEachPushTakesOnlyTheWebRoutes() {
        route(1, "tab-1", ConnectionChannel.WEB);
        route(1, "tab-2", ConnectionChannel.WEB);
        route(1, "connector", ConnectionChannel.AGENT);
        inbox.append(List.of(event(1, "read"), event(2, "read")));
        inbox.append(List.of(event(1, "hidden")));
        assertEquals(List.of("1", "1", "2"), numbers());
        var first = delivered.getFirst();
        assertEquals("inboxEvent", first.frame().get("type"));
        assertEquals(
                List.of("tab-1", "tab-2"),
                first.routes().stream()
                        .map(ConnectionRoutes.Route::connection)
                        .sorted()
                        .toList());
        assertTrue(delivered.get(1).routes().isEmpty(), "A user without a tab still gets the event stored");
        assertEquals(2, inbox.current(1));
        assertEquals(1, inbox.current(2));
        assertEquals(0, inbox.current(3));
        // Stream IDs are the event numbers, so a read can start at any of them.
        var ids =
                redis.opsForStream().range("user:{1}:inbox", org.springframework.data.domain.Range.unbounded()).stream()
                        .map(r -> r.getId().getValue())
                        .toList();
        assertEquals(List.of("0-1", "0-2"), ids);
        assertTrue(redis.getExpire("user:{1}:inbox") > 6 * 86400, "The stream expires after a week idle");
    }

    @Test
    void aCounterThatStartsAgainClearsTheOlderStream() {
        for (int i = 0; i < 3; i++) {
            inbox.append(List.of(event(1, "read")));
        }
        redis.delete("user:{1}");
        delivered.clear();
        inbox.append(List.of(event(1, "hidden")));
        assertEquals(List.of("1"), numbers());
        assertEquals(1L, redis.opsForStream().size("user:{1}:inbox"));
        var page = inbox.read(1, 0, 200);
        assertFalse(page.resetRequired());
        assertEquals(
                List.of("hidden"),
                page.events().stream().map(e -> e.get("kind")).toList());
        // A counter that went back without reaching 1 also starts a fresh stream instead of failing.
        inbox.append(List.of(event(1, "read"), event(1, "read")));
        redis.opsForHash().put("user:{1}", "inboxSeq", "1");
        delivered.clear();
        inbox.append(List.of(event(1, "read")));
        assertEquals(List.of("2"), numbers());
        assertEquals(1L, redis.opsForStream().size("user:{1}:inbox"));
        assertTrue(inbox.read(1, 0, 200).resetRequired());
        assertFalse(inbox.read(1, 1, 200).resetRequired());
    }

    @Test
    void readsPagesAndAsksForAResetWhenTheRangeIsNotKept() {
        for (int i = 0; i < 5; i++) {
            inbox.append(List.of(event(1, i % 2 == 0 ? "read" : "hidden")));
        }
        var page = inbox.read(1, 1, 2);
        assertEquals(5, page.inboxSeq());
        assertEquals(
                List.of("2", "3"),
                page.events().stream().map(e -> e.get("inboxSeq")).toList());
        assertEquals("7", page.events().getFirst().get("conversationId"));
        assertTrue(page.hasMore());
        assertFalse(inbox.read(1, 3, 200).hasMore());
        var current = inbox.read(1, 5, 200);
        assertFalse(current.resetRequired());
        assertTrue(current.events().isEmpty());
        // Ahead of the server: its counter went back, for example after a Redis failover.
        var ahead = inbox.read(1, 6, 200);
        assertTrue(ahead.resetRequired());
        assertEquals(5, ahead.inboxSeq());
        // Older than the oldest kept event.
        redis.opsForStream().delete("user:{1}:inbox", "0-1", "0-2");
        assertTrue(inbox.read(1, 0, 200).resetRequired());
        assertTrue(inbox.read(1, 1, 200).resetRequired());
        assertFalse(inbox.read(1, 2, 200).resetRequired());
        // The stream expired while the counter stayed.
        redis.delete("user:{1}:inbox");
        assertTrue(inbox.read(1, 4, 200).resetRequired());
        assertFalse(inbox.read(1, 5, 200).resetRequired());
    }

    @Test
    void moreThanAThousandBehindIsAResetAndTheStreamStaysNearItsLimit() {
        var batch = new ArrayList<Inbox.Event>();
        for (int i = 0; i < Inbox.KEPT + 100; i++) {
            batch.add(event(1, "read"));
        }
        inbox.append(batch);
        assertEquals(Inbox.KEPT + 100, inbox.current(1));
        long length = redis.opsForStream().size("user:{1}:inbox");
        // MAXLEN ~ trims whole stream nodes (100 entries each by default), never below the limit.
        assertTrue(length >= Inbox.KEPT && length < Inbox.KEPT + 100, "Stream length " + length);
        assertTrue(inbox.read(1, 99, 200).resetRequired());
        var kept = inbox.read(1, 100, 200);
        assertFalse(kept.resetRequired());
        assertEquals("101", kept.events().getFirst().get("inboxSeq"));
    }

    @Test
    void appendsForManyUsersShareOneRoundTrip() throws Exception {
        long delay = 100;
        try (var proxy = new DelayingProxy(valkey.getMappedPort(6379), delay);
                var slow = TestRedis.connect(url(proxy.port()))) {
            var remote = new Inbox(slow.template(), recording());
            remote.current(1);
            var batch = new ArrayList<Inbox.Event>();
            for (long user = 1; user <= 20; user++) {
                batch.add(event(user, "read"));
            }
            long started = System.nanoTime();
            remote.append(batch);
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            // One round trip is 2 x delay; twenty sequential scripts would take twenty of them.
            assertTrue(millis < 4 * 2 * delay, "Twenty appends took " + millis + " ms");
            assertEquals(20, delivered.size());
            for (long user = 1; user <= 20; user++) {
                assertEquals(1, inbox.current(user));
            }
        }
    }

    @Test
    void anAppendReadsTheRequestedRecordsInTheSameRoundTrip() throws Exception {
        route(3, "connector", ConnectionChannel.AGENT);
        redis.opsForHash().put("user:{3}", "agent", "{\"a\":1,\"b\":1}");
        long delay = 100;
        try (var proxy = new DelayingProxy(valkey.getMappedPort(6379), delay);
                var slow = TestRedis.connect(url(proxy.port()))) {
            var remote = new Inbox(slow.template(), recording());
            remote.current(1);
            long started = System.nanoTime();
            var records = remote.append(List.of(event(1, "read")), List.of(3L, 4L));
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(millis < 2 * 2 * delay, "The append and two record reads took " + millis + " ms");
            assertEquals(List.of(3L, 4L), List.copyOf(records.keySet()));
            assertEquals("{\"a\":1,\"b\":1}", records.get(3L).get("agent"));
            assertTrue(records.get(3L).containsKey("r:connector"));
            assertTrue(records.get(4L).isEmpty());
            assertEquals(1, delivered.size());
            assertFalse(redis.opsForHash().hasKey("user:{3}", "inboxSeq"));
        }
    }

    /** A TCP proxy that delays every chunk by a fixed time in each direction without reordering or batching. */
    static final class DelayingProxy implements AutoCloseable {
        private final ServerSocket server;
        private final List<Socket> sockets = new CopyOnWriteArrayList<>();
        private final int target;
        private final long delayMillis;
        private final AtomicLong order = new AtomicLong();

        DelayingProxy(int target, long delayMillis) throws IOException {
            this.target = target;
            this.delayMillis = delayMillis;
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread.ofVirtual().start(this::accept);
        }

        int port() {
            return server.getLocalPort();
        }

        private void accept() {
            try {
                while (true) {
                    var client = server.accept();
                    var upstream = new Socket(InetAddress.getLoopbackAddress(), target);
                    client.setTcpNoDelay(true);
                    upstream.setTcpNoDelay(true);
                    sockets.add(client);
                    sockets.add(upstream);
                    pipe(client.getInputStream(), upstream.getOutputStream());
                    pipe(upstream.getInputStream(), client.getOutputStream());
                }
            } catch (IOException closed) {
                // The proxy was closed.
            }
        }

        private void pipe(InputStream in, OutputStream out) {
            var queue = new DelayQueue<Chunk>();
            Thread.ofVirtual().start(() -> {
                var buffer = new byte[65536];
                try {
                    int read;
                    while ((read = in.read(buffer)) >= 0) {
                        queue.put(new Chunk(
                                System.nanoTime() + delayMillis * 1_000_000,
                                order.incrementAndGet(),
                                Arrays.copyOf(buffer, read)));
                    }
                } catch (IOException closed) {
                    // The connection ended.
                }
            });
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        out.write(queue.take().bytes());
                        out.flush();
                    }
                } catch (IOException | InterruptedException closed) {
                    // The connection ended.
                }
            });
        }

        @Override
        public void close() throws IOException {
            server.close();
            for (var socket : sockets) {
                socket.close();
            }
        }

        /** Chunks leave in arrival order; {@code order} breaks ties between equal due times. */
        record Chunk(long due, long order, byte[] bytes) implements Delayed {
            @Override
            public long getDelay(TimeUnit unit) {
                return unit.convert(due - System.nanoTime(), TimeUnit.NANOSECONDS);
            }

            @Override
            public int compareTo(Delayed other) {
                var chunk = (Chunk) other;
                return due != chunk.due ? Long.compare(due, chunk.due) : Long.compare(order, chunk.order);
            }
        }
    }
}
