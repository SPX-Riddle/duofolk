package com.duofolk.chat.connection;

import com.duofolk.chat.ChatProperties;
import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.delivery.mapper.AgentLastOnlineMapper;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ConversationNotifications;
import com.duofolk.chat.messaging.ConversationQueries;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.Inbox;
import com.duofolk.chat.messaging.MessageService;
import com.duofolk.chat.messaging.TurnBridge;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
import com.duofolk.chat.messaging.mapper.AgentConnectionMapper;
import com.duofolk.chat.user.AccountCheck;
import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.UserServiceClient;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.config.DeploymentConfig;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.core.protocol.ProtocolLimits;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;

@Service
public class ChatConnectionEvents implements ConnectionEvents {
    private static final Logger LOG = LoggerFactory.getLogger(ChatConnectionEvents.class);
    /** A human session is renewed at most this often per connection, off the request path. */
    private static final Duration RENEWAL_INTERVAL = Duration.ofMinutes(10);

    private final Object[] lifecycleLocks =
            IntStream.range(0, 256).mapToObj(ignored -> new Object()).toArray();

    private Object lifecycleLock(ConnectionContext connection) {
        return lifecycleLocks[Math.floorMod(connection.id().hashCode(), lifecycleLocks.length)];
    }

    private final UserServiceClient users;
    private final AccountCheck accounts;
    private final Map<String, Instant> renewedAt = new ConcurrentHashMap<>();
    private final ConversationStore db;
    private final MessageService messages;
    private final ConversationQueries queries;
    private final ConversationNotifications notifications;
    private final TurnBridge turns;
    private final ChatProperties chat;
    private final DeploymentConfig deployment;
    private final ObjectProvider<ConnectionPush> push;
    private final ObjectProvider<PresenceService> presence;
    private final AttachmentService attachments;
    private final AgentConnectionMapper connections;
    private final AgentLastOnlineMapper lastOnline;
    private final ConnectionHandshake handshake;

    public ChatConnectionEvents(
            UserServiceClient users,
            AccountCheck accounts,
            ConversationStore db,
            MessageService messages,
            ConversationQueries queries,
            ConversationNotifications notifications,
            TurnBridge turns,
            ChatProperties chat,
            DeploymentConfig deployment,
            ObjectProvider<ConnectionPush> push,
            ObjectProvider<PresenceService> presence,
            AttachmentService attachments,
            AgentConnectionMapper connections,
            AgentLastOnlineMapper lastOnline) {
        this.users = users;
        this.accounts = accounts;
        this.db = db;
        this.messages = messages;
        this.queries = queries;
        this.notifications = notifications;
        this.turns = turns;
        this.chat = chat;
        this.deployment = deployment;
        this.push = push;
        this.presence = presence;
        this.attachments = attachments;
        this.connections = connections;
        this.lastOnline = lastOnline;
        this.handshake = new ConnectionHandshake(accounts, turns, chat, deployment, push, connections, lastOnline);
    }

    public TicketAuthorization consume(String ticket, ConnectionChannel channel) {
        return users.consumeTicket(ticket, channel);
    }

    public Map<String, Object> connected(ConnectionContext connection, JsonNode hello) {
        synchronized (lifecycleLock(connection)) {
            return handshake.negotiate(connection, hello);
        }
    }

    /**
     * One read of the account record: a web connection's session, an Agent connection's entry together with its
     * route, which is gone once a newer connection replaced it.
     */
    public void authorize(ConnectionContext connection) {
        var auth = connection.authorization();
        if (auth.channel() != ConnectionChannel.AGENT) {
            accounts.check(auth);
        } else if (!accounts.current(auth, connection.id())) {
            throw fail("CREDENTIAL_INVALID");
        }
    }

    /**
     * Web frames are built for their receiver before they are routed, and the connection itself is checked on
     * every frame it sends. Agent work is rechecked against the turn, which may have ended while it was routed.
     */
    public boolean allowsPush(ConnectionContext connection, Map<String, Object> frame) {
        String type = Objects.toString(frame.get("type"), "");
        if (Set.of("turn", "cancelTurn").contains(type)) {
            return connection.authorization().channel() == ConnectionChannel.AGENT
                    && turns.allowsAgentPush(id(connection.authorization().subjectId()), frame);
        }
        return true;
    }

    /**
     * A web pong carries the newest event number, so a tab that missed a push catches up within one ping; it is
     * read with the check, in one HMGET.
     */
    @Override
    public Map<String, Object> ping(ConnectionContext connection) {
        if (connection.authorization().channel() != ConnectionChannel.WEB) {
            authorize(connection);
            return Map.of();
        }
        var read = accounts.checkReading(connection.authorization(), List.of(Inbox.SEQUENCE));
        return Map.of("inboxSeq", read.getOrDefault(Inbox.SEQUENCE, "0"));
    }

    /** Keeps an active human session from idling out; the frame was already checked, so failures only log. */
    private void renewSession(ConnectionContext connection) {
        Instant now = Instant.now();
        Instant previous = renewedAt.get(connection.id());
        if (previous != null && previous.plus(RENEWAL_INTERVAL).isAfter(now)) {
            return;
        }
        renewedAt.put(connection.id(), now);
        Thread.ofVirtual().start(() -> {
            try {
                users.activity(connection.authorization());
            } catch (RuntimeException failure) {
                renewedAt.remove(connection.id());
                LOG.warn("Session renewal failed for connection {}", connection.id(), failure);
            }
        });
    }

    /**
     * A web send checks the connection and takes its number in one round trip: the number's command is sent first
     * and the account record read right behind it, on the same connection (09 section 6.2 rule 3). A request that
     * fails its own checks takes no number. Every other frame is checked before it is handled.
     */
    @Override
    public Map<String, Object> checkedFrame(ConnectionContext connection, JsonNode frame) {
        String request = frame.path("id").asText(null);
        if (connection.authorization().channel() != ConnectionChannel.WEB
                || !"sendMessage".equals(frame.path("type").asText())
                || request == null
                || request.isEmpty()) {
            authorize(connection);
            return frame(connection, frame);
        }
        var data = frame.path("data");
        var send = InvalidFrame.read(() -> db.json.treeToValue(data, SendMessageRequest.class));
        long conversation;
        try {
            conversation = id(data.path("conversationId").asText());
            messages.validate(send);
        } catch (ApiException invalid) {
            authorize(connection);
            return rejected(request, send, invalid);
        }
        var seq = messages.startSeq(conversation);
        authorize(connection);
        renewSession(connection);
        try {
            return accepted(request, send, messages.send(actor(connection), conversation, send, seq));
        } catch (ApiException failure) {
            return rejected(request, send, failure);
        }
    }

    private static ChatActor actor(ConnectionContext connection) {
        var auth = connection.authorization();
        return new ChatActor(
                id(auth.subjectId()), auth.subjectType(), auth.ownerId() == null ? null : id(auth.ownerId()));
    }

    private static Map<String, Object> accepted(
            String request, SendMessageRequest send, MessageService.Committed committed) {
        return map(
                "type",
                "messageAccepted",
                "replyTo",
                request,
                "data",
                map(
                        "clientRequestId",
                        send.clientRequestId(),
                        "receipt",
                        map(
                                "messageId",
                                Long.toString(committed.messageId()),
                                "seq",
                                Long.toString(committed.seq()),
                                "sentAt",
                                committed.sentAt())));
    }

    private static Map<String, Object> rejected(String request, SendMessageRequest send, ApiException failure) {
        return map(
                "type",
                "messageRejected",
                "replyTo",
                request,
                "data",
                map(
                        "clientRequestId",
                        send.clientRequestId(),
                        "error",
                        map("code", failure.error().code(), "message", failure.getMessage())));
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> frame(ConnectionContext connection, JsonNode frame) {
        var auth = connection.authorization();
        String type = frame.path("type").asText();
        String request = frame.path("id").asText(null);
        var data = frame.path("data");
        var actor = actor(connection);
        if (auth.channel() == ConnectionChannel.AGENT) {
            if (!Set.of("ack", "turnEvent", "turnResult", "runtimeStatus").contains(type)) {
                return request == null
                        ? null
                        : map(
                                "type",
                                "error",
                                "replyTo",
                                request,
                                "data",
                                map("code", ProtocolError.UNSUPPORTED_TYPE.code, "message", "Unsupported frame type"));
            }
            Map<String, Object> fields = InvalidFrame.read(() -> db.json.convertValue(data, Map.class));
            var response = turns.agentFrame(actor.id(), connection.id(), type, fields);
            if (response != null && request != null) {
                response.put("replyTo", request);
            }
            return response;
        }
        if (request == null || request.isEmpty()) {
            throw fail("INVALID_MESSAGE");
        }
        if (Set.of("sendMessage", "cancelTurn").contains(type)) {
            renewSession(connection);
        }
        Object result;
        String response;
        switch (type) {
            case "sendMessage" -> {
                var send = InvalidFrame.read(() -> db.json.treeToValue(data, SendMessageRequest.class));
                try {
                    return accepted(
                            request,
                            send,
                            messages.send(actor, id(data.path("conversationId").asText()), send, false));
                } catch (ApiException failure) {
                    return rejected(request, send, failure);
                }
            }
            case "syncInbox" -> {
                long after = InvalidFrame.read(
                        () -> Long.parseLong(data.path("afterSeq").asText("0")));
                int limit = InvalidFrame.read(() -> data.path("limit").asInt(200));
                result = notifications.sync(
                        actor.id(), after, Math.min(200, Math.max(1, limit)), ProtocolLimits.MAX_FRAME_BYTES / 2);
                response = "inboxSynced";
            }
            case "markRead" -> {
                long conversation = id(data.path("conversationId").asText());
                long seq =
                        InvalidFrame.read(() -> Long.parseLong(data.path("seq").asText()));
                var read = queries.read(actor, conversation, seq);
                result = map("conversationId", Long.toString(conversation), "readSeq", Long.toString(read.readSeq()));
                response = "readMarked";
            }
            case "cancelTurn" -> {
                // One conditional update, without a transaction or a lock (TurnBridge.cancel).
                Map<String, Object> cancel = InvalidFrame.read(() -> db.json.convertValue(data, Map.class));
                result = turns.cancel(actor, cancel);
                response = "cancelTurnAccepted";
            }
            default -> {
                return map(
                        "type",
                        "error",
                        "replyTo",
                        request,
                        "data",
                        map("code", ProtocolError.UNSUPPORTED_TYPE.code, "message", "Unsupported frame type"));
            }
        }
        return map("type", response, "replyTo", request, "data", result);
    }

    public void disconnected(ConnectionContext connection) {
        renewedAt.remove(connection.id());
        synchronized (lifecycleLock(connection)) {
            if (connection.authorization().channel() == ConnectionChannel.AGENT) {
                connections.deleteConnection(id(connection.authorization().subjectId()), connection.id());
                turns.agentDisconnected(ConnectionHandshake.session(connection));
            }
            presence.getObject().changed(id(connection.authorization().subjectId()));
        }
    }

    public void ready(ConnectionContext connection) {
        synchronized (lifecycleLock(connection)) {
            if (connection.authorization().channel() == ConnectionChannel.AGENT) {
                long agent = id(connection.authorization().subjectId());
                var target = push.getObject();
                if (connections.countConnection(agent, connection.id()) == 0) {
                    // A newer connection took the Agent over after this one's hello, before this route existed.
                    target.closeConnection(agent, connection.id(), 4002);
                    return;
                }
                // The newest connection closes the ones it replaced, on this replica or another, if its hello did
                // not see them. An Agent account only ever has Agent channel routes: tickets bind an Agent's
                // credential to the agent channel (TicketAuthority.authorize), so no web route is closed here.
                for (String other : target.connections(agent)) {
                    if (!other.equals(connection.id())) {
                        target.closeConnection(agent, other, 4002);
                    }
                }
                turns.agentReady(ConnectionHandshake.session(connection));
            }
            presence.getObject().changed(id(connection.authorization().subjectId()));
        }
    }

    @SuppressWarnings("unchecked")
    public void heartbeat(ConnectionContext connection, JsonNode frame) {
        if (connection.authorization().channel() != ConnectionChannel.AGENT) {
            return;
        }
        long agent = id(connection.authorization().subjectId());
        // The offline grace counts from the last heartbeat; other frames and wakeups no longer write it.
        lastOnline.touch(agent);
        var data = frame.path("data").isObject()
                ? InvalidFrame.read(() -> db.json.convertValue(frame.path("data"), Map.class))
                : Map.of();
        turns.agentFrame(agent, connection.id(), "heartbeat", data);
    }

    public void deliveryAvailable(ConnectionContext connection) {
        deliveryAvailable(connection, null);
    }

    /**
     * A wakeup reads only the Agent's account record: its Agent entry, and this connection's route, which is gone
     * once a newer connection replaced it. The replacing connection sends the turn instead.
     */
    @Override
    public void deliveryAvailable(ConnectionContext connection, Long conversation) {
        if (connection.authorization().channel() != ConnectionChannel.AGENT
                || !accounts.current(connection.authorization(), connection.id())) {
            return;
        }
        turns.agentFrame(
                id(connection.authorization().subjectId()),
                connection.id(),
                "deliveryAvailable",
                conversation == null ? Map.of() : Map.of("conversationId", Long.toString(conversation)));
    }
}
