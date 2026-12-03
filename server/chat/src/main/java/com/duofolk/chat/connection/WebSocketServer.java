package com.duofolk.chat.connection;

import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.common.core.JacksonDefaults;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolConfig;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;

/** Embedded in the chat service. Database/account calls run in per-connection virtual workers. */
public class WebSocketServer implements ConnectionPush, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(WebSocketServer.class);
    private static final long SHUTDOWN_BUDGET_MILLIS = 50_000;

    private final long shutdownBudgetMillis;
    private final EventLoopGroup boss = new NioEventLoopGroup(1);
    private final EventLoopGroup workers = new NioEventLoopGroup(2);
    final ExecutorService business = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("chat-ws-business-", 0).factory());
    private final ExecutorService cleanupExecutor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("chat-ws-cleanup-", 0).factory());
    private final ScheduledExecutorService maintenance = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("chat-ws-maintenance").factory());
    final ConcurrentHashMap<String, WebSocketPeer> peers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ConnectionCleanup> cleanups = new ConcurrentHashMap<>();
    final AtomicInteger admitted = new AtomicInteger();
    final LongAdder droppedFrames = new LongAdder();
    private final LongAdder cleanupFailures = new LongAdder();
    final String replica = UUID.randomUUID().toString();
    final ConnectionEvents events;
    final ConnectionRoutes routes;
    final int businessCapacity;
    private final Channel server;
    private volatile boolean stopping;
    final JsonMapper json = JacksonDefaults.mapper();

    public int port() {
        return ((InetSocketAddress) server.localAddress()).getPort();
    }

    public int connectionCount() {
        return peers.size();
    }

    public long droppedFrames() {
        return droppedFrames.sum();
    }

    public int businessCapacity() {
        return businessCapacity;
    }

    public int pendingCleanups() {
        return cleanups.size();
    }

    public long cleanupFailures() {
        return cleanupFailures.sum();
    }

    public String lastCleanupError() {
        String result = null;
        for (var cleanup : cleanups.values()) {
            if (cleanup.lastError != null) {
                result = cleanup.lastError;
            }
        }
        return result;
    }

    public int pendingBusiness() {
        int pending = 0;
        for (var peer : peers.values()) {
            pending += peer.pendingBusiness();
        }
        return pending;
    }

    public WebSocketServer(
            int port,
            String basePath,
            int maximum,
            ConnectionEvents events,
            ConnectionRoutes routes,
            int businessCapacity)
            throws InterruptedException {
        this(port, basePath, maximum, events, routes, businessCapacity, SHUTDOWN_BUDGET_MILLIS);
    }

    WebSocketServer(
            int port,
            String basePath,
            int maximum,
            ConnectionEvents events,
            ConnectionRoutes routes,
            int businessCapacity,
            long shutdownBudgetMillis)
            throws InterruptedException {
        if (businessCapacity < 1) {
            throw new IllegalArgumentException("Invalid business capacity");
        }
        this.shutdownBudgetMillis = shutdownBudgetMillis;
        this.events = events;
        this.routes = routes;
        this.businessCapacity = businessCapacity;
        routes.start(replica, body -> business.execute(() -> receive(body)));
        String root = basePath == null ? "" : basePath.replaceAll("/+$", "");
        server = new ServerBootstrap()
                .group(boss, workers)
                .channel(NioServerSocketChannel.class)
                .childOption(ChannelOption.WRITE_BUFFER_WATER_MARK, new WriteBufferWaterMark(32768, 65536))
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    protected void initChannel(SocketChannel channel) {
                        channel.pipeline().addLast(new HttpServerCodec(), new HttpObjectAggregator(16384));
                        channel.pipeline().addLast(new SimpleChannelInboundHandler<FullHttpRequest>() {
                            protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
                                var uri = new QueryStringDecoder(request.uri());
                                String path = uri.path();
                                ConnectionChannel type = path.equals(root + "/ws/web/v1")
                                        ? ConnectionChannel.WEB
                                        : path.equals(root + "/ws/agent/v1") ? ConnectionChannel.AGENT : null;
                                if (type == null || !request.method().equals(HttpMethod.GET)) {
                                    reject(ctx, HttpResponseStatus.NOT_FOUND);
                                    return;
                                }
                                var tickets = uri.parameters().get("ticket");
                                if (tickets == null
                                        || tickets.size() != 1
                                        || tickets.getFirst().length() > 512) {
                                    reject(ctx, HttpResponseStatus.UNAUTHORIZED);
                                    return;
                                }
                                if (stopping || admitted.incrementAndGet() > maximum) {
                                    if (!stopping) {
                                        admitted.decrementAndGet();
                                    }
                                    reject(ctx, HttpResponseStatus.SERVICE_UNAVAILABLE);
                                    return;
                                }
                                var peer = new WebSocketPeer(
                                        WebSocketServer.this, ctx.channel(), tickets.getFirst(), type);
                                peers.put(peer.id, peer);
                                ctx.pipeline()
                                        .addLast(
                                                new IdleStateHandler(75, 0, 0),
                                                new WebSocketServerProtocolHandler(
                                                        WebSocketServerProtocolConfig.newBuilder()
                                                                .websocketPath(path)
                                                                .checkStartsWith(true)
                                                                .maxFramePayloadLength(1048576)
                                                                .build()),
                                                new WebSocketFrameAggregator(1048576),
                                                peer);
                                ctx.pipeline().remove(this);
                                ctx.fireChannelRead(request.retain());
                                ctx.executor()
                                        .schedule(
                                                () -> {
                                                    if (!peer.ready()) {
                                                        peer.close(4000);
                                                    }
                                                },
                                                10,
                                                TimeUnit.SECONDS);
                            }
                        });
                    }
                })
                .bind(port)
                .sync()
                .channel();
        maintenance.scheduleWithFixedDelay(() -> business.execute(this::renew), 10, 10, TimeUnit.SECONDS);
        maintenance.scheduleWithFixedDelay(() -> cleanupExecutor.execute(this::retryCleanups), 1, 1, TimeUnit.SECONDS);
    }

    private static void reject(ChannelHandlerContext ctx, HttpResponseStatus status) {
        ctx.writeAndFlush(new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status))
                .addListener(ChannelFutureListener.CLOSE);
    }

    /** SecureRandom may block on the event loop; a 128-bit thread-local value is unique enough. */
    static String newConnectionId() {
        var random = ThreadLocalRandom.current();
        return Long.toHexString(random.nextLong()) + Long.toHexString(random.nextLong());
    }

    /** Cleanup survives the peer; a forced one replaces any earlier attempt for the connection. */
    void cleanup(String id, ConnectionContext current, boolean force) {
        ConnectionCleanup selected;
        if (force) {
            selected = new ConnectionCleanup(current, routes, events, cleanups, cleanupFailures);
            cleanups.put(id, selected);
        } else {
            selected = cleanups.computeIfAbsent(
                    id, ignored -> new ConnectionCleanup(current, routes, events, cleanups, cleanupFailures));
        }
        try {
            cleanupExecutor.execute(selected::run);
        } catch (RejectedExecutionException shuttingDown) {
            // close() performs one final synchronous attempt.
        }
    }

    private void renew() {
        if (stopping) {
            return;
        }
        try {
            routes.renew(replica);
        } catch (RuntimeException unavailable) {
            // Routes are renewed again on the next tick; they stay valid for several ticks.
            LOG.warn("Replica route renewal failed", unavailable);
            return;
        }
        for (var peer : peers.values()) {
            try {
                business.execute(peer::renewRoute);
            } catch (RejectedExecutionException shuttingDown) {
                return;
            }
        }
    }

    private void retryCleanups() {
        if (stopping) {
            return;
        }
        long now = System.currentTimeMillis();
        for (var cleanup : cleanups.values()) {
            if (cleanup.due(now)) {
                try {
                    cleanupExecutor.execute(cleanup::run);
                } catch (RejectedExecutionException shuttingDown) {
                    return;
                }
            }
        }
    }

    public void user(long user, Map<String, Object> frame) {
        route(user, null, "frame", frame);
    }

    /** One route read for all users and one message per replica, however many users and frames. */
    @Override
    public void users(Map<Long, Map<String, Object>> frames) {
        if (frames.isEmpty()) {
            return;
        }
        var deliveries = new ArrayList<Delivery>();
        routes.routes(frames.keySet())
                .forEach((user, list) -> deliveries.add(new Delivery(user, list, frames.get(user))));
        deliver(deliveries);
    }

    /** One route read for all users and one message per replica, as {@link #users}. */
    @Override
    public void frames(Map<Long, List<Map<String, Object>>> frames) {
        if (frames.isEmpty()) {
            return;
        }
        var deliveries = new ArrayList<Delivery>();
        routes.routes(frames.keySet())
                .forEach((user, list) ->
                        frames.get(user).forEach(frame -> deliveries.add(new Delivery(user, list, frame))));
        deliver(deliveries);
    }

    /** Groups the frames by replica: one message per replica, written directly when the replica is this one. */
    @Override
    public void deliver(List<Delivery> deliveries) {
        var live = routes.live(deliveries.stream()
                .flatMap(d -> d.routes().stream())
                .map(ConnectionRoutes.Route::replica)
                .collect(Collectors.toSet()));
        var byReplica = new HashMap<String, List<Map<String, Object>>>();
        for (var delivery : deliveries) {
            var connections = new HashMap<String, List<String>>();
            for (var route : delivery.routes()) {
                if (live.contains(route.replica())) {
                    connections
                            .computeIfAbsent(route.replica(), r -> new ArrayList<>())
                            .add(route.connection());
                }
            }
            connections.forEach((target, ids) -> byReplica
                    .computeIfAbsent(target, r -> new ArrayList<>())
                    .add(Map.of("connections", ids, "data", delivery.frame())));
        }
        byReplica.forEach((target, items) -> {
            String body = json.writeValueAsString(Map.of("kind", "frames", "items", items));
            if (target.equals(replica)) {
                business.execute(() -> receive(body));
            } else {
                routes.publish(target, body);
            }
        });
    }

    public void connection(long user, String connection, Map<String, Object> frame) {
        route(user, connection, "frame", frame);
    }

    @Override
    public void direct(long user, String connection, Map<String, Object> frame) {
        var peer = peers.get(connection);
        if (peer != null && peer.context != null) {
            peer.enqueue(frame);
        } else {
            connection(user, connection, frame);
        }
    }

    public void closeConnection(long user, String connection, int code) {
        route(user, connection, "replace", Map.of("code", code));
    }

    public void deliveryAvailable(long agent) {
        route(agent, null, "delivery", Map.of());
    }

    @Override
    public void deliveryAvailable(long agent, long conversation, List<ConnectionRoutes.Route> routes) {
        var grouped = new HashMap<String, List<String>>();
        for (var route : routes) {
            grouped.computeIfAbsent(route.replica(), r -> new ArrayList<>()).add(route.connection());
        }
        send(grouped, "delivery", Map.of("conversationId", Long.toString(conversation)));
    }

    public List<String> connections(long user) {
        return routes.routes(user).stream()
                .map(ConnectionRoutes.Route::connection)
                .toList();
    }

    public boolean online(long user) {
        return !connections(user).isEmpty();
    }

    @Override
    public Set<Long> online(Collection<Long> users) {
        var online = new HashSet<Long>();
        routes.routes(users).forEach((user, list) -> {
            if (!list.isEmpty()) {
                online.add(user);
            }
        });
        return online;
    }

    @Override
    public Map<String, Set<Long>> stranded(Collection<String> replicas) {
        return routes.stranded(replicas);
    }

    @Override
    public void forget(Collection<String> replicas) {
        routes.forget(replicas);
    }

    public void close(long user, String credential, Long maximumVersion, String except, int code) {
        var data = new LinkedHashMap<String, Object>();
        data.put("credential", credential);
        data.put("maximumVersion", maximumVersion);
        data.put("except", except);
        data.put("code", code);
        route(user, null, "close", data);
    }

    private void route(long user, String connection, String kind, Map<String, Object> data) {
        var grouped = new HashMap<String, List<String>>();
        for (var route : routes.routes(user)) {
            if (connection == null || connection.equals(route.connection())) {
                grouped.computeIfAbsent(route.replica(), r -> new ArrayList<>()).add(route.connection());
            }
        }
        send(grouped, kind, data);
    }

    /** One message per replica; this replica's connections are handled without Redis. */
    private void send(Map<String, List<String>> grouped, String kind, Map<String, Object> data) {
        for (var entry : grouped.entrySet()) {
            String body = json.writeValueAsString(Map.of("kind", kind, "connections", entry.getValue(), "data", data));
            if (entry.getKey().equals(replica)) {
                business.execute(() -> receive(body));
            } else {
                routes.publish(entry.getKey(), body);
            }
        }
    }

    private void receive(String body) {
        var value = json.readTree(body);
        String kind = value.path("kind").asText();
        if (kind.equals("frames")) {
            for (var item : value.path("items")) {
                for (var id : item.path("connections")) {
                    var peer = peers.get(id.asText());
                    if (peer != null && peer.context != null) {
                        RemoteDelivery.apply(peer, "frame", item, events, json);
                    }
                }
            }
            return;
        }
        for (var id : value.path("connections")) {
            var peer = peers.get(id.asText());
            if (peer != null && peer.context != null) {
                RemoteDelivery.apply(peer, kind, value, events, json);
            }
        }
    }

    @Override
    public synchronized void close() {
        if (stopping) {
            return;
        }
        stopping = true;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(shutdownBudgetMillis);
        // A thread of either group cannot wait for that group to stop; it only starts the shutdown.
        boolean onEventLoop = onEventLoop(boss) || onEventLoop(workers);
        awaitUntil(server.close(), deadline, onEventLoop);
        maintenance.shutdownNow();
        var closing = List.copyOf(peers.values());
        closing.forEach(p -> p.close(4010));
        for (var peer : closing) {
            if (!awaitUntil(peer.channel.closeFuture(), deadline, onEventLoop)) {
                peer.channel.close();
            }
        }
        for (var cleanup : cleanups.values()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            runBounded(cleanup, remaining);
        }
        business.shutdown();
        await(business, deadline);
        cleanupExecutor.shutdown();
        await(cleanupExecutor, deadline);
        routes.close();
        var bossStopped = boss.shutdownGracefully(0, 1, TimeUnit.SECONDS);
        var workersStopped = workers.shutdownGracefully(0, 1, TimeUnit.SECONDS);
        // The termination promise can stay open even after the threads exit, for example when a
        // listener class can no longer be loaded because the jar was replaced underneath the JVM.
        boolean stopped = awaitUntil(bossStopped, deadline, onEventLoop);
        stopped = awaitUntil(workersStopped, deadline, onEventLoop) && stopped;
        if (!stopped) {
            LOG.warn("WebSocket event loops did not stop within {} ms; continuing shutdown", shutdownBudgetMillis);
        }
    }

    private static boolean onEventLoop(EventLoopGroup group) {
        for (var executor : group) {
            if (executor.inEventLoop()) {
                return true;
            }
        }
        return false;
    }

    private static boolean awaitUntil(Future<?> future, long deadline, boolean onEventLoop) {
        long remaining = deadline - System.nanoTime();
        if (onEventLoop || remaining <= 0) {
            return future.isDone();
        }
        return future.awaitUninterruptibly(remaining, TimeUnit.NANOSECONDS);
    }

    private static void await(ExecutorService executor, long deadline) {
        long remaining = deadline - System.nanoTime();
        try {
            if (remaining <= 0 || !executor.awaitTermination(remaining, TimeUnit.NANOSECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException stop) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void runBounded(ConnectionCleanup cleanup, long budgetNanos) {
        var finished = new AtomicBoolean();
        try {
            cleanupExecutor.execute(() -> {
                try {
                    cleanup.run();
                } finally {
                    finished.set(true);
                }
            });
        } catch (RejectedExecutionException shuttingDown) {
            return;
        }
        long deadline = System.nanoTime() + budgetNanos;
        while (!finished.get() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
        }
    }
}
