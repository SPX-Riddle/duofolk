package com.duofolk.chat.connection;

import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisConnectionException;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.timeout.IdleStateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One WebSocket connection: authentication, negotiation, bounded business work and outbound frames. Frames run in
 * two queues, each in order: sends and everything else in one, {@code syncInbox} in the other, so a slow catch-up
 * does not hold back a send. A ping is answered outside both.
 */
final class WebSocketPeer extends SimpleChannelInboundHandler<TextWebSocketFrame> {
    private static final Logger LOG = LoggerFactory.getLogger(WebSocketPeer.class);

    enum Phase {
        AUTHENTICATING,
        NEGOTIATING,
        REGISTERING,
        READY,
        CLOSED
    }

    private final WebSocketServer server;
    final String id = WebSocketServer.newConnectionId();
    final String ticket;
    final ConnectionChannel type;
    final Channel channel;
    final OutboundBuffer outgoing;
    final AtomicReference<Phase> phase = new AtomicReference<>(Phase.AUTHENTICATING);
    final AtomicBoolean launched = new AtomicBoolean();
    final AtomicBoolean renewing = new AtomicBoolean();
    final CountDownLatch authenticated = new CountDownLatch(1);
    private final BusinessQueue sends;
    private final BusinessQueue syncs;
    /** Pings being answered; at most the business capacity at once. */
    private final AtomicInteger pings = new AtomicInteger();

    volatile ConnectionContext context;
    long window = System.currentTimeMillis();
    long frames;

    WebSocketPeer(WebSocketServer server, Channel channel, String ticket, ConnectionChannel type) {
        this.server = server;
        this.outgoing = new OutboundBuffer(server.droppedFrames::increment);
        this.sends = new BusinessQueue(server.business, server.businessCapacity);
        this.syncs = new BusinessQueue(server.business, server.businessCapacity);
        this.channel = channel;
        this.ticket = ticket;
        this.type = type;
    }

    boolean ready() {
        return phase.get() == Phase.READY;
    }

    int pendingBusiness() {
        return sends.pending() + syncs.pending() + pings.get();
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object event) {
        if (event instanceof WebSocketServerProtocolHandler.HandshakeComplete) {
            if (launched.compareAndSet(false, true)) {
                server.business.submit(this::authenticate);
            }
        } else if (event instanceof IdleStateEvent) {
            close(4000);
        }
    }

    private void authenticate() {
        try {
            var authorization = server.events.consume(ticket, type);
            context = new ConnectionContext(id, server.replica, authorization, null, Instant.now());
            phase.compareAndSet(Phase.AUTHENTICATING, Phase.NEGOTIATING);
            if (phase.get() == Phase.CLOSED) {
                cleanup(false);
            }
        } catch (ApiException failure) {
            close(failure.error().equals(ErrorCode.AUTH_SERVICE_UNAVAILABLE) ? 4011 : 4001);
        } catch (RuntimeException unavailable) {
            LOG.warn("Connection ticket check failed", unavailable);
            close(4011);
        } finally {
            authenticated.countDown();
        }
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, TextWebSocketFrame frame) {
        long now = System.currentTimeMillis();
        if (now - window >= 1000) {
            window = now;
            frames = 0;
        }
        String text = frame.text();
        // An Agent streams several turns at once; the connector batches each turn's events.
        if (++frames > (type == ConnectionChannel.AGENT ? 1000 : 100)) {
            close(4008);
            return;
        }
        if (!submit(text)) {
            close(4011);
        }
    }

    /** False when the frame's queue is full. Until the hello is done every frame waits behind it in order. */
    private boolean submit(String text) {
        JsonNode frame;
        try {
            frame = server.json.readTree(text);
        } catch (JacksonException invalid) {
            // A client protocol error; the close code reports it.
            LOG.debug("Unreadable frame", invalid);
            close(4000);
            return true;
        }
        if (!ready()) {
            return sends.submit(() -> handle(frame));
        }
        return switch (frame.path("type").asText("")) {
            case "ping" -> ping(frame);
            case "syncInbox" -> syncs.submit(() -> handle(frame));
            default -> sends.submit(() -> handle(frame));
        };
    }

    private boolean ping(JsonNode frame) {
        if (pings.incrementAndGet() > server.businessCapacity) {
            pings.decrementAndGet();
            return false;
        }
        try {
            server.business.execute(() -> {
                try {
                    handle(frame);
                } finally {
                    pings.decrementAndGet();
                }
            });
        } catch (RejectedExecutionException shuttingDown) {
            pings.decrementAndGet();
        }
        return true;
    }

    private boolean awaitAuthenticated() {
        try {
            return authenticated.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void handle(JsonNode frame) {
        if (!awaitAuthenticated()) {
            return;
        }
        if (phase.get() == Phase.CLOSED) {
            return;
        }
        guarded(frame, () -> {
            if (!frame.isObject()
                    || !frame.path("type").isString()
                    || !frame.path("data").isObject()) {
                close(4000);
                return;
            }
            String requestType = frame.path("type").asText();
            if (phase.get() != Phase.READY) {
                if (!requestType.equals("hello")) {
                    close(4000);
                    return;
                }
                negotiate(frame);
                return;
            }
            if (requestType.equals("ping")) {
                pong(frame);
                return;
            }
            // Every frame but live turn events reads the account record, so a revoked connection is refused at its
            // next frame and a silent one at its next ping.
            var response = type == ConnectionChannel.AGENT && requestType.equals("turnEvent")
                    ? server.events.frame(context, frame)
                    : server.events.checkedFrame(context, frame);
            if (response != null) {
                enqueue(response);
            }
        });
    }

    /** The ping's check reads what the pong carries; an Agent's heartbeat then runs in order with its other frames. */
    private void pong(JsonNode frame) {
        var pong = new LinkedHashMap<String, Object>();
        pong.put("type", "pong");
        pong.put("data", server.events.ping(context));
        if (frame.has("id")) {
            pong.put("replyTo", frame.path("id").asText());
        }
        enqueue(pong);
        if (type == ConnectionChannel.AGENT
                && !sends.submit(() -> guarded(frame, () -> server.events.heartbeat(context, frame)))) {
            close(4011);
        }
    }

    /**
     * Runs a frame's work and answers its failure. Business errors reply {@code error}; a dependency that is
     * unavailable for now replies the retryable {@code UNAVAILABLE} and a server failure {@code INTERNAL}, both
     * keeping the connection. Only invalid authorization, protocol errors and a replaced connection close it.
     */
    private void guarded(JsonNode frame, Runnable work) {
        try {
            work.run();
        } catch (ApiException failure) {
            reply(frame, failure.error(), failure.getMessage());
            String name = failure.error().name();
            if (name.equals("UPGRADE_REQUIRED")) {
                close(4004);
            } else if (name.equals("ACCOUNT_BANNED")) {
                expire(4005);
            } else if (List.of("AUTH_REQUIRED", "CREDENTIAL_INVALID", "USER_DEACTIVATED")
                    .contains(name)) {
                expire(4003);
            } else if (phase.get() == Phase.CLOSED) {
                close(name.equals("INVALID_MESSAGE") ? 4000 : 4011);
            }
        } catch (RedisConnectionRoutes.ReplacedConnection replaced) {
            close(4002);
        } catch (RuntimeException failure) {
            switch (classify(failure)) {
                case UNAVAILABLE -> {
                    LOG.warn("Frame failed on an unavailable dependency", failure);
                    reply(frame, ErrorCode.UNAVAILABLE, "The service is temporarily unavailable");
                }
                case INTERNAL -> {
                    LOG.error("Frame failed on a server error", failure);
                    reply(frame, ErrorCode.INTERNAL, "An internal failure occurred");
                }
                case INVALID -> {
                    // The frame's data could not be read; the close code reports it.
                    LOG.debug("Frame rejected", failure);
                    close(4000);
                }
            }
        }
    }

    private void reply(JsonNode frame, ErrorCode code, String message) {
        var error = new LinkedHashMap<String, Object>();
        error.put("type", "error");
        if (frame.has("id")) {
            error.put("replyTo", frame.path("id").asText());
        }
        error.put("data", Map.of("code", code.code(), "message", message));
        enqueue(error);
    }

    /** How a frame's unexpected failure is answered; see {@link #classify}. */
    enum Failure {
        /** A dependency failing for now: the client may retry the same frame. */
        UNAVAILABLE,
        /** A server failure that a retry would meet again, such as a constraint or a statement error. */
        INTERNAL,
        /** The client's frame could not be read ({@link InvalidFrame}). */
        INVALID
    }

    /** Causes are followed a few levels deep, so a wrapped timeout still counts as one. */
    private static final int CAUSE_DEPTH = 8;

    /**
     * Only a frame that could not be read is the client's fault. Anything else thrown while handling it, a
     * {@link NullPointerException} or an {@link IllegalArgumentException} included, is a server failure.
     */
    static Failure classify(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < CAUSE_DEPTH; depth++, cause = cause.getCause()) {
            if (cause instanceof TransientDataAccessException
                    || cause instanceof RecoverableDataAccessException
                    || cause instanceof DataAccessResourceFailureException
                    || cause instanceof CannotCreateTransactionException
                    || cause instanceof RedisConnectionException
                    || cause instanceof RedisCommandTimeoutException
                    || cause instanceof ResourceAccessException
                    || cause instanceof HttpServerErrorException) {
                return Failure.UNAVAILABLE;
            }
        }
        return failure instanceof InvalidFrame ? Failure.INVALID : Failure.INTERNAL;
    }

    private void negotiate(JsonNode hello) {
        if (!phase.compareAndSet(Phase.NEGOTIATING, Phase.REGISTERING)) {
            return;
        }
        context = new ConnectionContext(
                id,
                server.replica,
                context.authorization(),
                hello.path("data").path("instanceId").asText(null),
                context.openedAt());
        try {
            var welcome = server.events.connected(context, hello);
            if (phase.get() == Phase.CLOSED) {
                cleanup(true);
                return;
            }
            var evicted = server.routes.register(context);
            for (var old : evicted) {
                server.routes.publish(
                        old.replica(),
                        server.json.writeValueAsString(
                                Map.of("kind", "replace", "connections", List.of(old.connection()))));
            }
            if (phase.get() == Phase.CLOSED || !phase.compareAndSet(Phase.REGISTERING, Phase.READY)) {
                cleanup(true);
                return;
            }
            if (!enqueue(welcome)) {
                cleanup(true);
                return;
            }
            if (phase.get() == Phase.READY) {
                server.events.ready(context);
            }
        } catch (RedisConnectionRoutes.ReplacedConnection replaced) {
            cleanup(true);
            close(4002);
        } catch (ApiException failure) {
            cleanup(true);
            phase.set(Phase.CLOSED);
            throw failure;
        } catch (RuntimeException unavailable) {
            LOG.warn("Connection registration failed", unavailable);
            cleanup(true);
            close(4011);
        }
    }

    private void cleanup(boolean force) {
        var current = context;
        if (current != null) {
            server.cleanup(id, current, force);
        }
    }

    boolean enqueue(Map<String, Object> frame) {
        String body = server.json.writeValueAsString(frame);
        if (!outgoing.offer(body, "turnStream".equals(frame.get("type")))) {
            close(4011);
            return false;
        }
        channel.eventLoop().execute(this::drain);
        return true;
    }

    void drain() {
        while (channel.isActive() && channel.isWritable()) {
            String body = outgoing.poll();
            if (body == null) {
                return;
            }
            channel.writeAndFlush(new TextWebSocketFrame(body));
        }
    }

    void close(int code) {
        channel.eventLoop().execute(() -> {
            if (channel.isActive()) {
                channel.writeAndFlush(new CloseWebSocketFrame(code, "Connection closed"))
                        .addListener(ChannelFutureListener.CLOSE);
            }
        });
    }

    void expire(int code) {
        if (type == ConnectionChannel.WEB) {
            enqueue(Map.of(
                    "type",
                    "authExpired",
                    "data",
                    Map.of("reason", code == 4005 ? "accountBanned" : "sessionExpired")));
        }
        close(code);
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        drain();
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        phase.set(Phase.CLOSED);
        if (server.peers.remove(id, this)) {
            server.admitted.decrementAndGet();
            sends.clear();
            syncs.clear();
            cleanup(false);
        }
    }

    /**
     * Renewal runs outside the bounded client-frame queue, so it needs its own
     * post-register close check to avoid writing a route after cleanup.
     */
    void renewRoute() {
        if (!renewing.compareAndSet(false, true)) {
            return;
        }
        boolean registerStarted = false;
        try {
            if (phase.get() != Phase.READY) {
                return;
            }
            var current = context;
            if (current == null) {
                return;
            }
            try {
                registerStarted = true;
                for (var old : server.routes.register(current)) {
                    server.routes.publish(
                            old.replica(),
                            server.json.writeValueAsString(
                                    Map.of("kind", "replace", "connections", List.of(old.connection()))));
                }
                if (phase.get() != Phase.READY) {
                    cleanup(true);
                }
            } catch (RedisConnectionRoutes.ReplacedConnection replaced) {
                close(4002);
            } catch (ApiException failure) {
                if (registerStarted && phase.get() != Phase.READY) {
                    cleanup(true);
                }
                if (!failure.error().equals(ErrorCode.AUTH_SERVICE_UNAVAILABLE)) {
                    expire(failure.error().name().equals("ACCOUNT_BANNED") ? 4005 : 4003);
                }
            } catch (RuntimeException unavailable) {
                // The register call may already have written. A closed connection
                // keeps a cleanup so the unknown write is removed by connection id.
                LOG.warn("Connection route renewal failed", unavailable);
                if (phase.get() != Phase.READY) {
                    cleanup(true);
                }
            }
        } finally {
            renewing.set(false);
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable error) {
        close(4000);
    }
}
