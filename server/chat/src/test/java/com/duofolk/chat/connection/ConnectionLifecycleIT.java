package com.duofolk.chat.connection;

import com.duofolk.chat.ChatTestDb;
import com.duofolk.chat.TestSettings;
import com.duofolk.chat.messaging.AgentConnectionLifecycle;
import com.duofolk.chat.messaging.ChatTestSupport;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.UserServiceClient;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestHttp;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.InternalServiceClient;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariDataSource;
import io.lettuce.core.RedisClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConnectionLifecycleIT {
    MySQLContainer<?> mysql;
    GenericContainer<?> valkey;
    HikariDataSource source;
    JdbcTemplate jdbc;
    AtomicLong ids;
    String redisUrl;
    String hello;
    UserServiceClient users;
    HttpServer stub;

    @BeforeAll
    public void start() throws Exception {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql()
                // As application.yml: a send and a delivery send several statements at once.
                .withUrlParam("allowMultiQueries", "true")
                .withDatabaseName("connection_lifecycle")
                .withUrlParam("connectionTimeZone", "UTC")
                .withUrlParam("forceConnectionTimeZoneToSession", "true");
        mysql.start();
        valkey = IntegrationContainers.valkey();
        valkey.start();
        redisUrl = "redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379);

        source = new HikariDataSource();
        source.setJdbcUrl(mysql.getJdbcUrl());
        source.setUsername(mysql.getUsername());
        source.setPassword(mysql.getPassword());
        source.setMaximumPoolSize(12);
        jdbc = new JdbcTemplate(source);
        TestSchema.apply(source, "chat");
        ids = new AtomicLong(10000);
        hello = Files.readString(Path.of("src/test/resources/fixtures/agent/v1/hello.json"));

        var mapper = JacksonDefaults.mapper();
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            var body = mapper.readTree(exchange.getRequestBody().readAllBytes());
            byte[] output = mapper.writeValueAsBytes(ApiResponse.success(body, "test"));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, output.length);
            exchange.getResponseBody().write(output);
            exchange.close();
        });
        stub.start();
        users = new UserServiceClient(new InternalServiceClient(
                URI.create("http://127.0.0.1:" + stub.getAddress().getPort()),
                "chat",
                "test",
                Clock.systemUTC(),
                TestHttp.TIMEOUTS));
    }

    @AfterAll
    public void stop() {
        if (stub != null) {
            stub.stop(0);
        }
        if (source != null) {
            source.close();
        }
        if (valkey != null) {
            valkey.stop();
        }
        if (mysql != null) {
            mysql.stop();
        }
    }

    @BeforeEach
    public void reset() {
        for (String table : jdbc.queryForList("""
            SELECT table_name FROM information_schema.tables
            WHERE table_schema=DATABASE()
            """, String.class)) {
            jdbc.execute("TRUNCATE TABLE `" + table + "`");
        }
        var client = RedisClient.create(redisUrl);
        try (var connection = client.connect()) {
            connection.sync().flushall();
        } finally {
            client.shutdown();
        }
    }

    @Test
    void disconnectWhileConnectedIsPausedDoesNotLeaveGhostRoute() throws Exception {
        var fixture = fixture(TestRoutes.connect(redisUrl));
        fixture.events.pauseConnected = true;
        try (var app = fixture.start()) {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/agent/v1?ticket=ghost", listener);
            ws.sendText(hello, true).join();
            assertTrue(fixture.events.connectedEntered.await(5, TimeUnit.SECONDS));

            ws.abort();
            fixture.events.disconnectedBeforeRelease.await(1500, TimeUnit.MILLISECONDS);
            fixture.events.release();
            assertTrue(fixture.events.settled.await(5, TimeUnit.SECONDS));

            assertClean(app, fixture);
            assertEquals(0, fixture.events.ready.get());
        }
    }

    @Test
    void disconnectDuringRouteRegistrationRemovesLateRoute() throws Exception {
        var routes = new BlockingRoutes(TestRoutes.connect(redisUrl));
        var fixture = fixture(routes);
        routes.blockNextRegister = true;
        try (var app = fixture.start()) {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/agent/v1?ticket=register", listener);
            ws.sendText(hello, true).join();
            assertTrue(routes.registerEntered.await(5, TimeUnit.SECONDS));

            ws.abort();
            fixture.events.disconnectedBeforeRelease.await(1500, TimeUnit.MILLISECONDS);
            fixture.events.release();
            routes.releaseRegister.countDown();
            assertTrue(fixture.events.settled.await(5, TimeUnit.SECONDS));

            assertClean(app, fixture);
        }
    }

    @Test
    void lateDisconnectOfReplacedConnectionKeepsNewConnection() throws Exception {
        var fixture = fixture(TestRoutes.connect(redisUrl));
        try (var app = fixture.start()) {
            var firstListener = new Listener();
            var first = open(app.port(), "/ws/agent/v1?ticket=old", firstListener);
            first.sendText(hello, true).join();
            assertTrue(firstListener.next().contains("welcome"));
            String firstId =
                    jdbc.queryForObject("SELECT connection_id FROM agent_connection WHERE agent_id=3", String.class);
            fixture.events.pauseDisconnectId = firstId;

            first.abort();
            assertTrue(fixture.events.disconnectEntered.await(5, TimeUnit.SECONDS));

            var secondListener = new Listener();
            var second = open(app.port(), "/ws/agent/v1?ticket=new", secondListener);
            second.sendText(hello, true).join();
            assertTrue(secondListener.next().contains("welcome"));
            String secondId =
                    jdbc.queryForObject("SELECT connection_id FROM agent_connection WHERE agent_id=3", String.class);
            assertNotEquals(firstId, secondId);
            assertEquals(List.of(secondId), routeIds(fixture));

            fixture.events.releaseDisconnect.countDown();
            assertTrue(fixture.events.disconnectFinished.await(5, TimeUnit.SECONDS));

            assertEquals(
                    secondId,
                    jdbc.queryForObject("SELECT connection_id FROM agent_connection WHERE agent_id=3", String.class));
            assertEquals(List.of(secondId), routeIds(fixture));
            second.abort();
        }
    }

    @Test
    void normalHandshakeAndCloseKeepRouteAndAgentConnectionConsistent() throws Exception {
        var fixture = fixture(TestRoutes.connect(redisUrl));
        try (var app = fixture.start()) {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/agent/v1?ticket=normal", listener);
            ws.sendText(hello, true).join();
            assertTrue(listener.next().contains("welcome"));
            String connection =
                    jdbc.queryForObject("SELECT connection_id FROM agent_connection WHERE agent_id=3", String.class);
            assertEquals(List.of(connection), routeIds(fixture));

            ws.abort();
            assertTrue(fixture.events.disconnectFinished.await(5, TimeUnit.SECONDS));
            assertTrue(fixture.routes.routes(3).isEmpty());
            assertEquals(0, agentConnectionCount());
        }
    }

    @Test
    void registerReplyLostAfterWriteIsCompensated() throws Exception {
        var routes = new FaultyRoutes(TestRoutes.connect(redisUrl));
        routes.failRegisterAfterWrite = true;
        var fixture = fixture(routes);
        try (var app = fixture.start()) {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/agent/v1?ticket=lost-register", listener);
            ws.sendText(hello, true).join();

            assertTrue(waitFor(() -> routes.registerCalls.get() == 1, 5));
            assertTrue(waitFor(() -> routes.removeCalls.get() >= 1, 5));
            assertTrue(waitFor(() -> routes.routes(3).isEmpty(), 5));
            assertTrue(waitFor(() -> agentConnectionCount() == 0, 5));
        }
    }

    @Test
    void routeRemoveFailureIsRetriedWithoutNewConnection() throws Exception {
        var routes = new FaultyRoutes(TestRoutes.connect(redisUrl));
        routes.failRemoveBefore = true;
        var fixture = fixture(routes);
        try (var app = fixture.start()) {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/agent/v1?ticket=remove-failure", listener);
            ws.sendText(hello, true).join();
            assertTrue(listener.next().contains("welcome"));

            ws.abort();
            assertTrue(waitFor(() -> routes.routes(3).isEmpty(), 5));
            assertTrue(waitFor(() -> agentConnectionCount() == 0, 5));
            assertTrue(waitFor(() -> cleanupFailures(app) >= 1, 5));
            assertTrue(waitFor(() -> pendingCleanups(app) == 0, 5));
        }
    }

    @Test
    void agentConnectionDeleteFailureIsRetriedWithoutNewConnection() throws Exception {
        var fixture = fixture(TestRoutes.connect(redisUrl));
        fixture.events.failDisconnectOnce = true;
        try (var app = fixture.start()) {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/agent/v1?ticket=disconnect-failure", listener);
            ws.sendText(hello, true).join();
            assertTrue(listener.next().contains("welcome"));

            ws.abort();
            assertTrue(waitFor(() -> agentConnectionCount() == 0, 5));
            assertTrue(waitFor(() -> fixture.routes.routes(3).isEmpty(), 5));
            assertTrue(waitFor(() -> cleanupFailures(app) >= 1, 5));
            assertTrue(waitFor(() -> pendingCleanups(app) == 0, 5));
        }
    }

    @Test
    void oldCleanupRetryAfterReplacementKeepsNewConnection() throws Exception {
        var fixture = fixture(TestRoutes.connect(redisUrl));
        try (var app = fixture.start()) {
            var firstListener = new Listener();
            var first = open(app.port(), "/ws/agent/v1?ticket=old-failure", firstListener);
            first.sendText(hello, true).join();
            assertTrue(firstListener.next().contains("welcome"));
            String firstId =
                    jdbc.queryForObject("SELECT connection_id FROM agent_connection WHERE agent_id=3", String.class);

            fixture.events.pauseDisconnectId = firstId;
            fixture.events.failAfterDisconnectPause = true;
            first.abort();
            assertTrue(fixture.events.disconnectEntered.await(5, TimeUnit.SECONDS));

            var secondListener = new Listener();
            var second = open(app.port(), "/ws/agent/v1?ticket=new-after-failure", secondListener);
            second.sendText(hello, true).join();
            assertTrue(secondListener.next().contains("welcome"));
            String secondId =
                    jdbc.queryForObject("SELECT connection_id FROM agent_connection WHERE agent_id=3", String.class);
            assertNotEquals(firstId, secondId);

            fixture.events.releaseDisconnect.countDown();
            assertTrue(waitFor(() -> cleanupFailures(app) >= 1, 5));
            assertTrue(waitFor(() -> fixture.events.disconnectFinished.getCount() == 0, 5));

            assertEquals(
                    secondId,
                    jdbc.queryForObject("SELECT connection_id FROM agent_connection WHERE agent_id=3", String.class));
            assertEquals(List.of(secondId), routeIds(fixture));
            second.abort();
        }
    }

    @Test
    void cleanupFailureAtShutdownRemainsObservableAndBounded() throws Exception {
        var fixture = fixture(TestRoutes.connect(redisUrl));
        fixture.events.failDisconnectAlways = true;
        var app = fixture.start();
        try {
            var listener = new Listener();
            var ws = open(app.port(), "/ws/agent/v1?ticket=shutdown-failure", listener);
            ws.sendText(hello, true).join();
            assertTrue(listener.next().contains("welcome"));

            ws.abort();
            assertTrue(waitFor(() -> cleanupFailures(app) >= 1, 5));
            long started = System.nanoTime();
            app.close();
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(elapsed < 10_000);
            assertTrue(cleanupFailures(app) >= 1);
            assertTrue(pendingCleanups(app) >= 1);
            assertNotNull(lastCleanupError(app));
        } finally {
            app.close();
        }
    }

    @Test
    void typedResumeAndLifecycleReachTheTurnAdapter() throws Exception {
        var fixture = fixture(TestRoutes.connect(redisUrl));
        try (var app = fixture.start()) {
            var listener = new Listener();
            var socket = open(app.port(), "/ws/agent/v1?ticket=resume", listener);
            var frame = JacksonDefaults.mapper().readTree(hello).deepCopy();
            ((ObjectNode) frame.path("data"))
                    .set("activeTurns", JacksonDefaults.mapper().readTree("""
                                            [{"turnType":"chat","conversationId":"4201","turnId":"9007199254740993"},
                                             {"turnType":"event","turnId":"9007199254740993"}]
                                            """));
            socket.sendText(JacksonDefaults.mapper().writeValueAsString(frame), true)
                    .join();
            assertTrue(listener.next().contains("welcome"));
            assertTrue(waitFor(() -> fixture.turns.hellos.size() == 1, 5));
            var received = fixture.turns.hellos.getFirst();
            assertEquals(
                    List.of(
                            new AgentConnectionLifecycle.TurnRef("chat", 4201L, 9007199254740993L),
                            new AgentConnectionLifecycle.TurnRef("event", null, 9007199254740993L)),
                    received.activeTurns());
            assertEquals(
                    frame.path("data").path("instanceId").asText(),
                    received.session().instanceId());
            assertEquals(
                    frame.path("data").path("runtime").path("runtimeId").asText(),
                    received.runtime().kind());
            String connection = received.session().connectionId();
            assertEquals(3, received.session().agentId());
            assertTrue(waitFor(() -> fixture.turns.effects.contains("ready:" + connection), 5));
            assertEquals(List.of(connection), routeIds(fixture));
            socket.abort();
            assertTrue(waitFor(() -> fixture.turns.effects.contains("disconnected:" + connection), 5));
            assertTrue(fixture.turns.effects.indexOf("opened:" + connection)
                    < fixture.turns.effects.indexOf("ready:" + connection));
            assertTrue(fixture.turns.effects.indexOf("ready:" + connection)
                    < fixture.turns.effects.indexOf("disconnected:" + connection));
        }
    }

    @Test
    void malformedActiveTurnsNeverCreateAnAgentConnection() throws Exception {
        var fixture = fixture(TestRoutes.connect(redisUrl));
        try (var app = fixture.start()) {
            var frame = JacksonDefaults.mapper().readTree(hello).deepCopy();
            ((ObjectNode) frame.path("data"))
                    .set("activeTurns", JacksonDefaults.mapper().readTree("[{\"turnId\":7}]"));
            var listener = new Listener();
            var socket = open(app.port(), "/ws/agent/v1?ticket=invalid-resume", listener);
            socket.sendText(JacksonDefaults.mapper().writeValueAsString(frame), true)
                    .join();
            assertTrue(listener.next().contains("error"));
            assertTrue(fixture.turns.hellos.isEmpty());
            assertEquals(0, agentConnectionCount());
            socket.abort();
        }
    }

    static boolean waitFor(BooleanSupplier condition, long seconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(20);
        }
        return condition.getAsBoolean();
    }

    static long cleanupFailures(WebSocketServer app) {
        return (long) observable(app, "cleanupFailures", 0L);
    }

    static int pendingCleanups(WebSocketServer app) {
        return (int) observable(app, "pendingCleanups", 0);
    }

    static String lastCleanupError(WebSocketServer app) {
        return (String) observable(app, "lastCleanupError", null);
    }

    static Object observable(WebSocketServer app, String method, Object missing) {
        try {
            return app.getClass().getMethod(method).invoke(app);
        } catch (NoSuchMethodException older) {
            return missing;
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    void assertClean(WebSocketServer app, Fixture fixture) {
        assertEquals(0, app.connectionCount());
        assertTrue(fixture.routes.routes(3).isEmpty());
        assertEquals(0, agentConnectionCount());
    }

    public int agentConnectionCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM agent_connection WHERE agent_id=3", Integer.class);
    }

    public List<String> routeIds(Fixture fixture) {
        return fixture.routes.routes(3).stream()
                .map(ConnectionRoutes.Route::connection)
                .toList();
    }

    public Fixture fixture(ConnectionRoutes routes) {
        return new Fixture(routes);
    }

    final class Fixture {
        final ChatTestSupport.Accounts accounts = new ChatTestSupport.Accounts();
        final ConversationStore db;
        final PushHolder push = new PushHolder();
        final PausingEvents events;
        final ChatTestSupport.Turns turns = new ChatTestSupport.Turns();
        final ConnectionRoutes routes;

        Fixture(ConnectionRoutes routes) {
            accounts.add(1, "human", null);
            accounts.add(2, "human", null);
            accounts.add(3, "agent", 1L);
            var mappers = new ChatTestDb(jdbc);
            db = mappers.store(
                    ids::incrementAndGet, JacksonDefaults.mapper(), new DataSourceTransactionManager(source));
            var presence = new PresenceService(push, accounts);
            var delegate = new ChatConnectionEvents(
                    users,
                    users::recheck,
                    db,
                    null,
                    null,
                    null,
                    turns,
                    TestSettings.chat(),
                    TestSettings.deployment(),
                    provider(push),
                    provider(presence),
                    null,
                    mappers.connections,
                    mappers.lastOnline);
            events = new PausingEvents(delegate);
            this.routes = routes;
        }

        WebSocketServer start() throws InterruptedException {
            var app = new WebSocketServer(0, "", 20, events, routes, 128);
            push.target = app;
            return app;
        }
    }

    static <T> ObjectProvider<T> provider(T value) {
        return new ObjectProvider<>() {
            public T getObject() {
                return value;
            }

            public T getObject(Object... args) {
                return value;
            }

            public T getIfAvailable() {
                return value;
            }

            public T getIfUnique() {
                return value;
            }
        };
    }

    static final class PushHolder implements ConnectionPush {
        volatile ConnectionPush target;

        public void user(long user, Map<String, Object> frame) {
            target.user(user, frame);
        }

        public void connection(long user, String connection, Map<String, Object> frame) {
            target.connection(user, connection, frame);
        }

        public void closeConnection(long user, String connection, int code) {
            target.closeConnection(user, connection, code);
        }

        public void close(long user, String credential, Long maximumVersion, String except, int code) {
            target.close(user, credential, maximumVersion, except, code);
        }

        public void deliveryAvailable(long agent) {
            target.deliveryAvailable(agent);
        }

        public boolean online(long user) {
            return target.online(user);
        }

        public List<String> connections(long user) {
            return target.connections(user);
        }
    }

    static final class PausingEvents implements ConnectionEvents {
        final ConnectionEvents delegate;
        volatile boolean pauseConnected;
        final CountDownLatch connectedEntered = new CountDownLatch(1);
        final CountDownLatch releaseConnected = new CountDownLatch(1);
        final AtomicInteger ready = new AtomicInteger();
        final CountDownLatch disconnectedBeforeRelease = new CountDownLatch(1);
        final CountDownLatch settled = new CountDownLatch(1);
        final AtomicBoolean released = new AtomicBoolean();
        volatile boolean failDisconnectOnce;
        volatile boolean failDisconnectAlways;
        volatile boolean failAfterDisconnectPause;
        volatile String pauseDisconnectId;
        final CountDownLatch disconnectEntered = new CountDownLatch(1);
        final CountDownLatch releaseDisconnect = new CountDownLatch(1);
        final CountDownLatch disconnectFinished = new CountDownLatch(1);

        PausingEvents(ConnectionEvents delegate) {
            this.delegate = delegate;
        }

        public TicketAuthorization consume(String ticket, ConnectionChannel channel) {
            return new TicketAuthorization("3", UserType.AGENT, "1", "digest", 2, null, ConnectionChannel.AGENT);
        }

        public Map<String, Object> connected(ConnectionContext connection, JsonNode hello) {
            if (pauseConnected) {
                pauseConnected = false;
                connectedEntered.countDown();
                try {
                    releaseConnected.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            return delegate.connected(connection, hello);
        }

        public void ready(ConnectionContext connection) {
            ready.incrementAndGet();
            if (released.get()) {
                settled.countDown();
            }
            delegate.ready(connection);
        }

        public void authorize(ConnectionContext connection) {
            delegate.authorize(connection);
        }

        public boolean allowsPush(ConnectionContext connection, Map<String, Object> frame) {
            return delegate.allowsPush(connection, frame);
        }

        public Map<String, Object> frame(ConnectionContext connection, JsonNode frame) {
            return delegate.frame(connection, frame);
        }

        public void disconnected(ConnectionContext connection) {
            if (connection.id().equals(pauseDisconnectId)) {
                disconnectEntered.countDown();
                try {
                    releaseDisconnect.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                pauseDisconnectId = null;
                if (failAfterDisconnectPause) {
                    failAfterDisconnectPause = false;
                    throw new IllegalStateException("injected disconnect failure after replacement");
                }
            }
            if (failDisconnectAlways || failDisconnectOnce) {
                if (failDisconnectOnce) {
                    failDisconnectOnce = false;
                }
                throw new IllegalStateException("injected disconnect failure");
            }
            try {
                delegate.disconnected(connection);
            } finally {
                if (!released.get()) {
                    disconnectedBeforeRelease.countDown();
                }
                if (released.get()) {
                    settled.countDown();
                }
                disconnectFinished.countDown();
            }
        }

        public void deliveryAvailable(ConnectionContext connection) {
            delegate.deliveryAvailable(connection);
        }

        void release() {
            released.set(true);
            releaseConnected.countDown();
        }
    }

    static final class BlockingRoutes implements ConnectionRoutes {
        final ConnectionRoutes delegate;
        final CountDownLatch registerEntered = new CountDownLatch(1);
        final CountDownLatch releaseRegister = new CountDownLatch(1);
        volatile boolean blockNextRegister;

        BlockingRoutes(ConnectionRoutes delegate) {
            this.delegate = delegate;
        }

        public void start(String replica, Consumer<String> receive) {
            delegate.start(replica, receive);
        }

        public List<Route> register(ConnectionContext connection) {
            if (blockNextRegister) {
                blockNextRegister = false;
                registerEntered.countDown();
                try {
                    releaseRegister.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            return delegate.register(connection);
        }

        public void remove(ConnectionContext connection) {
            delegate.remove(connection);
        }

        public List<Route> routes(long user) {
            return delegate.routes(user);
        }

        public void publish(String replica, String message) {
            delegate.publish(replica, message);
        }

        public void renew(String replica) {
            delegate.renew(replica);
        }

        public void close() {
            delegate.close();
        }
    }

    static final class FaultyRoutes implements ConnectionRoutes {
        final ConnectionRoutes delegate;
        final AtomicInteger registerCalls = new AtomicInteger();
        final AtomicInteger removeCalls = new AtomicInteger();
        volatile boolean failRegisterAfterWrite;
        volatile boolean failRemoveBefore;
        volatile boolean failRemoveAlways;

        FaultyRoutes(ConnectionRoutes delegate) {
            this.delegate = delegate;
        }

        public void start(String replica, Consumer<String> receive) {
            delegate.start(replica, receive);
        }

        public List<Route> register(ConnectionContext connection) {
            registerCalls.incrementAndGet();
            var result = delegate.register(connection);
            if (failRegisterAfterWrite) {
                failRegisterAfterWrite = false;
                throw new IllegalStateException("injected register response loss");
            }
            return result;
        }

        public void remove(ConnectionContext connection) {
            removeCalls.incrementAndGet();
            if (failRemoveAlways) {
                throw new IllegalStateException("injected remove failure");
            }
            if (failRemoveBefore) {
                failRemoveBefore = false;
                throw new IllegalStateException("injected remove failure");
            }
            delegate.remove(connection);
        }

        public List<Route> routes(long user) {
            return delegate.routes(user);
        }

        public void publish(String replica, String message) {
            delegate.publish(replica, message);
        }

        public void renew(String replica) {
            delegate.renew(replica);
        }

        public void close() {
            delegate.close();
        }
    }

    static final class Listener implements WebSocket.Listener {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        final StringBuilder text = new StringBuilder();

        public void onOpen(WebSocket socket) {
            socket.request(1);
        }

        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                messages.add(text.toString());
                text.setLength(0);
            }
            socket.request(1);
            return null;
        }

        public CompletionStage<?> onClose(WebSocket socket, int code, String reason) {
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
}
