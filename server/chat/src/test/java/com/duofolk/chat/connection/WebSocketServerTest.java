package com.duofolk.chat.connection;

import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisConnectionException;
import io.netty.channel.nio.NioEventLoopGroup;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import reactor.blockhound.BlockHound;
import reactor.blockhound.BlockingOperationError;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebSocketServerTest {
    @BeforeAll
    static void detectBlocking() {
        BlockHound.builder()
                .nonBlockingThreadPredicate(
                        existing -> existing.or(thread -> thread.getName().contains("nioEventLoopGroup")))
                .install();
    }

    @SuppressWarnings("checkstyle:IllegalCatch") // BlockHound reports blocking calls as an Error.
    @Test
    void blockingDetectorIsActiveOnNettyEventLoops() throws Exception {
        var loop = new NioEventLoopGroup(1);
        try {
            var detected = new CompletableFuture<Throwable>();
            loop.execute(() -> {
                try {
                    Thread.sleep(1);
                    detected.complete(null);
                } catch (Throwable failure) {
                    detected.complete(failure);
                }
            });
            assertInstanceOf(BlockingOperationError.class, detected.get(5, TimeUnit.SECONDS));
        } finally {
            loop.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }

    static class Routes implements ConnectionRoutes {
        final Map<String, Route> entries = new ConcurrentHashMap<>();
        Consumer<String> receiver;

        public void start(String replica, Consumer<String> receive) {
            receiver = receive;
        }

        public List<Route> register(ConnectionContext c) {
            entries.put(
                    c.id(),
                    new Route(
                            c.id(),
                            c.replica(),
                            c.openedAt().toEpochMilli(),
                            c.authorization().channel()));
            return List.of();
        }

        public void remove(ConnectionContext c) {
            entries.remove(c.id());
        }

        public List<Route> routes(long user) {
            return new ArrayList<>(entries.values());
        }

        public void publish(String replica, String message) {
            receiver.accept(message);
        }

        public void renew(String replica) {}

        public void close() {}
    }

    static class Events implements ConnectionEvents {
        final Set<String> tickets = ConcurrentHashMap.newKeySet();
        final AtomicBoolean authorized = new AtomicBoolean(true);
        final AtomicBoolean offEventLoop = new AtomicBoolean(true);

        public TicketAuthorization consume(String ticket, ConnectionChannel channel) {
            checkThread();
            if (!tickets.add(ticket) || ticket.equals("bad")) {
                throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Invalid ticket");
            }
            return new TicketAuthorization("1", UserType.HUMAN, null, "digest", 1, "generation", channel);
        }

        public Map<String, Object> connected(ConnectionContext c, JsonNode hello) {
            checkThread();
            return Map.of("type", "welcome", "data", Map.of("connectionId", c.id()));
        }

        public void authorize(ConnectionContext c) {
            checkThread();
            if (!authorized.get()) {
                throw new ApiException(ErrorCode.AUTH_REQUIRED, "Expired");
            }
        }

        public Map<String, Object> frame(ConnectionContext c, JsonNode frame) {
            checkThread();
            return Map.of(
                    "type",
                    "error",
                    "replyTo",
                    frame.path("id").asText(),
                    "data",
                    Map.of("code", 10012, "message", "Unsupported"));
        }

        public void disconnected(ConnectionContext c) {
            checkThread();
        }

        public void deliveryAvailable(ConnectionContext c) {
            checkThread();
        }

        void checkThread() {
            if (!Thread.currentThread().isVirtual()) {
                offEventLoop.set(false);
            }
        }
    }

    static class Listener implements WebSocket.Listener {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        StringBuilder text = new StringBuilder();

        public void onOpen(WebSocket ws) {
            ws.request(1);
        }

        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                messages.add(text.toString());
                text.setLength(0);
            }
            ws.request(1);
            return null;
        }

        public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
            closed.complete(code);
            return null;
        }

        String next() throws Exception {
            String result = messages.poll(5, TimeUnit.SECONDS);
            assertNotNull(result);
            return result;
        }
    }

    static WebSocket open(int port, String path, Listener listener) throws Exception {
        return HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + path), listener)
                .get(5, TimeUnit.SECONDS);
    }

    @Test
    void authenticatedPrefixedConnectionOffloadsAllBusinessAndRechecksEveryFrame() throws Exception {
        var events = new Events();
        var routes = new Routes();
        try (var app = new WebSocketServer(0, "/nested/chat", 10, events, routes, 128)) {
            var listener = new Listener();
            var ws = open(app.port(), "/nested/chat/ws/web/v1?ticket=one", listener);
            ws.sendText("{\"type\":\"hello\",\"data\":{}}", true).join();
            assertTrue(listener.next().contains("welcome"));
            ws.sendText("{\"type\":\"ping\",\"id\":\"probe\",\"data\":{}}", true)
                    .join();
            assertTrue(listener.next().contains("pong"));
            app.user(1, Map.of("type", "notice", "data", Map.of()));
            assertTrue(listener.next().contains("notice"));
            // A revoked connection that only listens is refused at its next ping.
            events.authorized.set(false);
            ws.sendText("{\"type\":\"ping\",\"id\":\"late\",\"data\":{}}", true).join();
            assertEquals(4003, listener.closed.get(5, TimeUnit.SECONDS));
            assertTrue(listener.next().contains("\"replyTo\":\"late\""));
            assertTrue(listener.next().contains("authExpired"));
            assertTrue(listener.messages.isEmpty());
            assertTrue(events.offEventLoop.get());
        }
    }

    @Test
    void localTurnFramesSkipTheRecheckAndWakeupsCarryTheirConversation() throws Exception {
        var checked = new CopyOnWriteArrayList<Object>();
        var woken = new LinkedBlockingQueue<String>();
        var events = new Events() {
            @Override
            public boolean allowsPush(ConnectionContext c, Map<String, Object> frame) {
                checked.add(frame.get("type"));
                return true;
            }

            @Override
            public void deliveryAvailable(ConnectionContext c, Long conversation) {
                woken.add(c.id() + ":" + conversation);
            }
        };
        var routes = new Routes();
        try (var app = new WebSocketServer(0, "", 10, events, routes, 128)) {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/web/v1?ticket=one", listener);
            ws.sendText("{\"type\":\"hello\",\"data\":{}}", true).join();
            String connection = app.json
                    .readTree(listener.next())
                    .path("data")
                    .path("connectionId")
                    .asText();
            app.direct(1, connection, Map.of("type", "turn", "data", Map.of()));
            assertTrue(listener.next().contains("\"turn\""));
            assertTrue(checked.isEmpty(), "a frame built on the connection's replica is not checked again");
            app.connection(1, connection, Map.of("type", "turn", "data", Map.of()));
            assertTrue(listener.next().contains("\"turn\""));
            assertEquals(List.of("turn"), checked, "a routed frame is");
            app.deliveryAvailable(1, 42, List.of(routes.entries.get(connection)));
            assertEquals(connection + ":42", woken.poll(5, TimeUnit.SECONDS));
            app.deliveryAvailable(1);
            assertEquals(connection + ":null", woken.poll(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void syncAndPingDoNotWaitForASlowSendAndAnUnavailableDependencyKeepsTheConnection() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var events = new Events() {
            @Override
            public Map<String, Object> frame(ConnectionContext c, JsonNode frame) {
                checkThread();
                String id = frame.path("id").asText();
                switch (frame.path("type").asText()) {
                    case "sendMessage" -> {
                        entered.countDown();
                        try {
                            assertTrue(release.await(5, TimeUnit.SECONDS));
                        } catch (InterruptedException interrupted) {
                            throw new AssertionError(interrupted);
                        }
                        return Map.of("type", "messageAccepted", "replyTo", id, "data", Map.of());
                    }
                    case "syncInbox" -> {
                        return Map.of("type", "inboxSynced", "replyTo", id, "data", Map.of());
                    }
                    case "markRead" -> throw new QueryTimeoutException("The database did not answer");
                    default -> {
                        return super.frame(c, frame);
                    }
                }
            }
        };
        try (var app = new WebSocketServer(0, "", 10, events, new Routes(), 128)) {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/web/v1?ticket=lanes", listener);
            ws.sendText("{\"type\":\"hello\",\"data\":{}}", true).join();
            assertTrue(listener.next().contains("welcome"));
            ws.sendText("{\"type\":\"sendMessage\",\"id\":\"send\",\"data\":{}}", true)
                    .join();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            ws.sendText("{\"type\":\"ping\",\"id\":\"ping\",\"data\":{}}", true).join();
            assertTrue(listener.next().contains("\"replyTo\":\"ping\""), "a ping is answered while a send runs");
            ws.sendText("{\"type\":\"syncInbox\",\"id\":\"sync\",\"data\":{}}", true)
                    .join();
            assertTrue(listener.next().contains("inboxSynced"), "a sync does not wait for the send");
            release.countDown();
            assertTrue(listener.next().contains("messageAccepted"));

            ws.sendText("{\"type\":\"markRead\",\"id\":\"read\",\"data\":{}}", true)
                    .join();
            var failed = app.json.readTree(listener.next());
            assertEquals("error", failed.path("type").asText());
            assertEquals("read", failed.path("replyTo").asText());
            assertEquals(
                    ErrorCode.UNAVAILABLE.code(),
                    failed.path("data").path("code").asInt());
            ws.sendText("{\"type\":\"ping\",\"id\":\"again\",\"data\":{}}", true)
                    .join();
            assertTrue(listener.next().contains("\"replyTo\":\"again\""), "the connection stays open");
            assertFalse(listener.closed.isDone());
            assertTrue(events.offEventLoop.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void unexpectedFailuresAreClassifiedByWhetherARetryCanSucceed() {
        var sql = new SQLException("broken");
        Map<RuntimeException, WebSocketPeer.Failure> cases = new LinkedHashMap<>();
        cases.put(new QueryTimeoutException("slow"), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new TransientDataAccessResourceException("busy"), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new RecoverableDataAccessException("reconnect"), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new DataAccessResourceFailureException("down"), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new CannotGetJdbcConnectionException("pool"), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new RedisConnectionFailureException("down"), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new CannotCreateTransactionException("pool"), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new RedisConnectionException("down"), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new RedisCommandTimeoutException("slow"), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(
                new RedisSystemException("wrapped", new RedisCommandTimeoutException("slow")),
                WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new ResourceAccessException("refused"), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE), WebSocketPeer.Failure.UNAVAILABLE);
        cases.put(new DuplicateKeyException("taken"), WebSocketPeer.Failure.INTERNAL);
        cases.put(new DataIntegrityViolationException("constraint"), WebSocketPeer.Failure.INTERNAL);
        cases.put(new BadSqlGrammarException("read", "SELECT", sql), WebSocketPeer.Failure.INTERNAL);
        cases.put(new UnexpectedRollbackException("rolled back"), WebSocketPeer.Failure.INTERNAL);
        cases.put(new IllegalTransactionStateException("nested"), WebSocketPeer.Failure.INTERNAL);
        cases.put(new RedisCommandExecutionException("WRONGTYPE"), WebSocketPeer.Failure.INTERNAL);
        cases.put(new HttpClientErrorException(HttpStatus.BAD_REQUEST), WebSocketPeer.Failure.INTERNAL);
        cases.put(
                new IllegalStateException("wrapped", new DuplicateKeyException("taken")),
                WebSocketPeer.Failure.INTERNAL);
        // Thrown by the server's own work, these are its failures; only a frame that cannot be read is the client's.
        cases.put(new IllegalArgumentException("not a number"), WebSocketPeer.Failure.INTERNAL);
        cases.put(new NullPointerException("missing field"), WebSocketPeer.Failure.INTERNAL);
        cases.put(new InvalidFrame(new IllegalArgumentException("not a number")), WebSocketPeer.Failure.INVALID);
        cases.put(new InvalidFrame(new NullPointerException("missing field")), WebSocketPeer.Failure.INVALID);
        cases.forEach((failure, expected) -> assertEquals(
                expected, WebSocketPeer.classify(failure), failure.getClass().getSimpleName()));
    }

    @Test
    void aServerFailureKeepsTheConnectionAndOnlyInvalidInputClosesIt() throws Exception {
        var events = new Events() {
            @Override
            public Map<String, Object> frame(ConnectionContext c, JsonNode frame) {
                checkThread();
                throw switch (frame.path("type").asText()) {
                    case "timeout" -> new RedisCommandTimeoutException("Valkey did not answer");
                    case "duplicate" -> new DuplicateKeyException("A row with this key exists");
                    case "rejected" -> new HttpClientErrorException(HttpStatus.BAD_REQUEST);
                    case "bug" -> new IllegalArgumentException("A server bug");
                    case "missing" -> new NullPointerException("A server bug");
                    default -> new InvalidFrame(new IllegalArgumentException("Not a number"));
                };
            }
        };
        try (var app = new WebSocketServer(0, "", 10, events, new Routes(), 128)) {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/web/v1?ticket=failures", listener);
            ws.sendText("{\"type\":\"hello\",\"data\":{}}", true).join();
            assertTrue(listener.next().contains("welcome"));
            for (var expected : List.of(
                    List.of("timeout", ErrorCode.UNAVAILABLE.code()),
                    List.of("duplicate", ErrorCode.INTERNAL.code()),
                    List.of("rejected", ErrorCode.INTERNAL.code()),
                    List.of("bug", ErrorCode.INTERNAL.code()),
                    List.of("missing", ErrorCode.INTERNAL.code()))) {
                String type = (String) expected.get(0);
                ws.sendText("{\"type\":\"" + type + "\",\"id\":\"" + type + "\",\"data\":{}}", true)
                        .join();
                var reply = app.json.readTree(listener.next());
                assertEquals("error", reply.path("type").asText(), type);
                assertEquals(type, reply.path("replyTo").asText());
                assertEquals(expected.get(1), reply.path("data").path("code").asInt(), type);
                assertFalse(listener.closed.isDone(), type + " keeps the connection");
            }
            ws.sendText("{\"type\":\"malformed\",\"id\":\"malformed\",\"data\":{}}", true)
                    .join();
            assertEquals(4000, listener.closed.get(5, TimeUnit.SECONDS));
            assertTrue(events.offEventLoop.get());
        }
    }

    @Test
    void rejectsWrongPathsMissingTicketsAndReplays() throws Exception {
        try (var app = new WebSocketServer(0, "", 10, new Events(), new Routes(), 128)) {
            assertThrows(ExecutionException.class, () -> open(app.port(), "/ws", new Listener()));
            assertThrows(ExecutionException.class, () -> open(app.port(), "/ws/web/v1", new Listener()));
            var first = new Listener();
            var ws = open(app.port(), "/ws/web/v1?ticket=one", first);
            ws.sendText("{\"type\":\"hello\",\"data\":{}}", true).join();
            first.next();
            ws.sendClose(1000, "done").join();
            var second = new Listener();
            open(app.port(), "/ws/web/v1?ticket=one", second);
            assertEquals(4001, second.closed.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void admissionLimitIsEnforcedBeforeUpgradeAndHelloHasDeadline() throws Exception {
        try (var app = new WebSocketServer(0, "", 1, new Events(), new Routes(), 128)) {
            var first = new Listener();
            open(app.port(), "/ws/web/v1?ticket=one", first);
            var failure = assertThrows(
                    ExecutionException.class, () -> open(app.port(), "/ws/web/v1?ticket=two", new Listener()));
            assertEquals(
                    503,
                    ((WebSocketHandshakeException) failure.getCause())
                            .getResponse()
                            .statusCode());
            assertEquals(4000, first.closed.get(12, TimeUnit.SECONDS));
        }
    }

    @Test
    void gracefulStopWaitsForAnAlreadyRunningWrite() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var committed = new AtomicBoolean();
        var events = new Events() {
            @Override
            public Map<String, Object> frame(ConnectionContext c, JsonNode frame) {
                entered.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    committed.set(true);
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
                return Map.of("type", "accepted", "data", Map.of());
            }
        };
        var app = new WebSocketServer(0, "", 10, events, new Routes(), 128);
        try {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/web/v1?ticket=shutdown", listener);
            ws.sendText("{\"type\":\"hello\",\"data\":{}}", true).join();
            listener.next();
            ws.sendText("{\"type\":\"write\",\"id\":\"one\",\"data\":{}}", true).join();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var closing = executor.submit(() -> {
                    app.close();
                });
                assertEquals(4010, listener.closed.get(5, TimeUnit.SECONDS));
                assertFalse(closing.isDone());
                release.countDown();
                closing.get(5, TimeUnit.SECONDS);
                assertTrue(committed.get());
            }
        } finally {
            release.countDown();
            app.close();
        }
    }

    @Test
    void stopReturnsWithinItsBudgetWhileAnEventLoopNeverStops() throws Exception {
        long budget = 1500;
        var app = new WebSocketServer(0, "", 10, new Events(), new Routes(), 128, budget);
        var spinning = new CountDownLatch(1);
        var release = new AtomicBoolean();
        try {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/web/v1?ticket=stuck", listener);
            ws.sendText("{\"type\":\"hello\",\"data\":{}}", true).join();
            listener.next();
            // A busy loop keeps the connection's event loop, and so its group, from terminating.
            // BlockHound treats Thread.onSpinWait as blocking, so this spins on the volatile read alone.
            app.peers.values().iterator().next().channel.eventLoop().execute(() -> {
                spinning.countDown();
                while (!release.get()) {
                    // spin
                }
            });
            assertTrue(spinning.await(5, TimeUnit.SECONDS));
            long started = System.nanoTime();
            app.close();
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(elapsed < budget + 1000, "close took " + elapsed + " ms");
        } finally {
            release.set(true);
            app.close();
        }
    }

    @Test
    void sendBufferDropsOnlyStreamsThenRejectsReliableOverflow() {
        var dropped = new AtomicInteger();
        var buffer = new OutboundBuffer(dropped::incrementAndGet);
        for (int i = 0; i < 256; i++) {
            assertTrue(buffer.offer("stream", true));
        }
        assertTrue(buffer.offer("receipt", false));
        assertEquals(256, buffer.size());
        assertEquals(1, dropped.get());
        while (buffer.size() > 0) {
            buffer.poll();
        }
        for (int i = 0; i < 256; i++) {
            assertTrue(buffer.offer("receipt", false));
        }
        assertFalse(buffer.offer("other", false));
        assertTrue(buffer.offer("stream", true));
        assertEquals(256, buffer.size());
        assertEquals(3, dropped.get());
        assertFalse(new OutboundBuffer().offer("x".repeat(1048577), false));
    }

    @Test
    void businessQueueIsBoundedAndOverflowClosesWhileCleanupStillRuns() throws Exception {
        // Warm SecureRandom on the test thread so the older implementation's
        // event-loop UUID does not trip BlockHound before the queue assertion.
        UUID.randomUUID();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var removed = new CountDownLatch(1);
        var events = new Events() {
            @Override
            public Map<String, Object> frame(ConnectionContext c, JsonNode frame) {
                entered.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return Map.of("type", "pong", "data", Map.of());
            }

            @Override
            public void disconnected(ConnectionContext c) {
                super.disconnected(c);
                removed.countDown();
            }
        };
        var routes = new Routes();
        try (var app = new WebSocketServer(0, "", 10, events, routes, 128)) {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/web/v1?ticket=backpressure", listener);
            ws.sendText("{\"type\":\"hello\",\"data\":{}}", true).join();
            assertTrue(listener.next().contains("welcome"));
            ws.sendText("{\"type\":\"probe\",\"id\":\"p0\",\"data\":{}}", true).join();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            // Pings are answered outside the queue, so other frames fill it.
            for (int i = 0; i < 160; i++) {
                try {
                    ws.sendText("{\"type\":\"probe\",\"id\":\"q" + i + "\",\"data\":{}}", true);
                } catch (RuntimeException closed) {
                    break;
                }
                Thread.sleep(16);
                assertTrue(pendingTasks(app) <= 128);
            }
            assertEquals(4011, listener.closed.get(5, TimeUnit.SECONDS));
            assertTrue(pendingTasks(app) <= 128);
            assertTrue(removed.await(5, TimeUnit.SECONDS));
            assertTrue(routes.entries.isEmpty());
        } finally {
            release.countDown();
        }
    }

    static int pendingTasks(WebSocketServer app) {
        try {
            return (int) app.getClass().getMethod("pendingBusiness").invoke(app);
        } catch (NoSuchMethodException older) {
            try {
                var peersField = WebSocketServer.class.getDeclaredField("peers");
                peersField.setAccessible(true);
                var peers = (Map<?, ?>) peersField.get(app);
                int total = 0;
                for (var peer : peers.values()) {
                    var lifecycleField = peer.getClass().getDeclaredField("lifecycle");
                    lifecycleField.setAccessible(true);
                    var lifecycle = lifecycleField.get(peer);
                    var tasksField = lifecycle.getClass().getDeclaredField("tasks");
                    tasksField.setAccessible(true);
                    total += ((Collection<?>) tasksField.get(lifecycle)).size();
                }
                return total;
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }
}
