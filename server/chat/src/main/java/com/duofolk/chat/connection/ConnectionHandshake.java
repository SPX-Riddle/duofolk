package com.duofolk.chat.connection;

import com.duofolk.chat.ChatProperties;
import com.duofolk.chat.delivery.mapper.AgentLastOnlineMapper;
import com.duofolk.chat.messaging.AgentConnectionLifecycle;
import com.duofolk.chat.messaging.Inbox;
import com.duofolk.chat.messaging.TurnBridge;
import com.duofolk.chat.messaging.entity.AgentConnectionDO;
import com.duofolk.chat.messaging.mapper.AgentConnectionMapper;
import com.duofolk.chat.user.AccountCheck;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.common.core.config.DeploymentConfig;
import com.duofolk.common.core.protocol.Product;
import com.duofolk.common.core.protocol.ProtocolLimits;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.JsonNode;

import java.math.BigInteger;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;

/** The hello exchange: protocol and connector checks, and taking over the Agent's one connection. */
final class ConnectionHandshake {
    private final AccountCheck accounts;
    private final TurnBridge turns;
    private final ChatProperties chat;
    private final DeploymentConfig deployment;
    private final ObjectProvider<ConnectionPush> push;
    private final AgentConnectionMapper connections;
    private final AgentLastOnlineMapper lastOnline;

    ConnectionHandshake(
            AccountCheck accounts,
            TurnBridge turns,
            ChatProperties chat,
            DeploymentConfig deployment,
            ObjectProvider<ConnectionPush> push,
            AgentConnectionMapper connections,
            AgentLastOnlineMapper lastOnline) {
        this.accounts = accounts;
        this.turns = turns;
        this.chat = chat;
        this.deployment = deployment;
        this.push = push;
        this.connections = connections;
        this.lastOnline = lastOnline;
    }

    Map<String, Object> negotiate(ConnectionContext connection, JsonNode hello) {
        var data = hello.path("data");
        var client = data.path("client");
        if (!data.path("protocol").asText().equals(Product.PROTOCOL_VERSION)) {
            throw fail("UPGRADE_REQUIRED");
        }
        if (!client.path("name").isString() || !client.path("version").isString()) {
            throw fail("INVALID_MESSAGE");
        }
        var auth = connection.authorization();
        boolean agent = auth.channel() == ConnectionChannel.AGENT;
        // A web welcome carries the newest event number, read together with the check.
        var read = accounts.checkReading(auth, agent ? List.of() : List.of(Inbox.SEQUENCE));
        if (agent) {
            String version = client.path("version").asText();
            if (!atLeast(version, connectorMinVersion())) {
                throw fail("UPGRADE_REQUIRED");
            }
            if (!client.path("os").isString()
                    || !client.path("arch").isString()
                    || !data.path("runtime").path("runtimeId").isString()
                    || data.path("runtime").has("kind")
                    || !data.path("runtime").path("version").isString()
                    || connection.instanceId() == null
                    || connection.instanceId().isBlank()
                    || connection.instanceId().length() > 128) {
                throw fail("INVALID_MESSAGE");
            }
            var resume = new AgentConnectionLifecycle.Hello(
                    session(connection),
                    activeTurns(data.path("activeTurns")),
                    new AgentConnectionLifecycle.Client(
                            client.path("name").asText(),
                            version,
                            client.path("os").asText(),
                            client.path("arch").asText()),
                    new AgentConnectionLifecycle.Runtime(
                            data.path("runtime").path("runtimeId").asText(),
                            data.path("runtime").path("version").asText()));
            var current = new AgentConnectionDO();
            current.setAgentId(id(auth.subjectId()));
            current.setConnectionId(connection.id());
            current.setConnectorInstanceId(connection.instanceId());
            current.setReplicaId(connection.replica());
            current.setAccountStatusVersion(auth.statusVersion());
            current.setConnectorVersion(version);
            current.setConnectedAt(connection.openedAt().truncatedTo(ChronoUnit.MILLIS));
            // The newest connection, by when it opened and then by its ID, owns the row whatever order the hellos
            // arrive in, without a transaction: an older connection is refused here, before its welcome, and the
            // one this connection replaces is closed through its route on whichever replica holds it. A hello that
            // raced a newer one past this read loses the upsert, and readiness closes it.
            var previous = connections.selectCurrent(current.getAgentId());
            boolean replacing = previous != null && !previous.getConnectionId().equals(connection.id());
            if (replacing && newer(previous, current)) {
                throw new RedisConnectionRoutes.ReplacedConnection();
            }
            connections.upsert(current);
            if (replacing) {
                push.getObject().closeConnection(current.getAgentId(), previous.getConnectionId(), 4002);
            }
            turns.agentOpened(resume);
            lastOnline.touch(id(auth.subjectId()));
        }
        var limits = map(
                "maxFrameBytes",
                ProtocolLimits.MAX_FRAME_BYTES,
                "pingIntervalSeconds",
                chat.pingIntervalSeconds(),
                "idleTimeoutSeconds",
                chat.idleTimeoutSeconds(),
                "maxTextCodePoints",
                deployment.maxTextCodePoints(),
                "maxAttachments",
                ProtocolLimits.MAX_ATTACHMENTS,
                "maxFullTextAttachments",
                ProtocolLimits.MAX_FULL_TEXT_ATTACHMENTS,
                "maxFileBytes",
                deployment.maxFileBytes(),
                "maxTotalAttachmentBytes",
                ProtocolLimits.MAX_TOTAL_ATTACHMENT_BYTES,
                "webSyncIntervalSeconds",
                deployment.webSyncIntervalSeconds());
        if (agent) {
            limits.put("turnIdleTimeoutSeconds", (int) chat.turnIdleTimeoutSeconds());
        }
        var welcome = map(
                "protocol",
                Product.PROTOCOL_VERSION,
                "connectionId",
                connection.id(),
                "features",
                agent ? List.of("turn.events", "turn.cancel") : List.of("message.send", "inbox.sync"),
                "limits",
                limits,
                "time",
                map(
                        "wireTimeZone",
                        "UTC",
                        "displayTimeZone",
                        deployment.displayTimeZone(),
                        "serverTime",
                        Instant.now()));
        if (agent) {
            welcome.put(
                    "connector",
                    map(
                            "minVersion",
                            connectorMinVersion(),
                            "latestVersion",
                            connectorVersion(chat.connectorLatestVersion())));
            welcome.put("runModeCeiling", "full");
        } else {
            welcome.put("inboxSeq", read.getOrDefault(Inbox.SEQUENCE, "0"));
        }
        return map("type", "welcome", "data", welcome);
    }

    /** Whether {@code row} names a connection opened after {@code than}, or at the same time with a larger ID. */
    private static boolean newer(AgentConnectionDO row, AgentConnectionDO than) {
        int order = row.getConnectedAt().compareTo(than.getConnectedAt());
        return order > 0 || order == 0 && row.getConnectionId().compareTo(than.getConnectionId()) > 0;
    }

    static AgentConnectionLifecycle.Session session(ConnectionContext connection) {
        return new AgentConnectionLifecycle.Session(
                id(connection.authorization().subjectId()),
                connection.id(),
                connection.replica(),
                connection.instanceId(),
                connection.authorization().statusVersion(),
                connection.openedAt());
    }

    private static List<AgentConnectionLifecycle.TurnRef> activeTurns(JsonNode value) {
        if (!value.isArray() || value.size() > 10000) {
            throw fail("INVALID_MESSAGE");
        }
        var result = new ArrayList<AgentConnectionLifecycle.TurnRef>();
        for (var item : value) {
            if (!item.path("turnType").isTextual()
                    || !item.path("turnId").isTextual()
                    || !Set.of("chat", "event").contains(item.path("turnType").asText())
                    || item.path("turnType").asText().equals("chat")
                            && !item.path("conversationId").isString()
                    || item.path("turnType").asText().equals("event") && item.has("conversationId")) {
                throw fail("INVALID_MESSAGE");
            }
            Long conversationId = item.path("turnType").asText().equals("chat")
                    ? id(item.path("conversationId").asText())
                    : null;
            result.add(new AgentConnectionLifecycle.TurnRef(
                    item.path("turnType").asText(),
                    conversationId,
                    id(item.path("turnId").asText())));
        }
        return result;
    }

    // The exact protocol match decides compatibility; a minimum only retires specific connector releases.
    private static final String NO_CONNECTOR_VERSION = "0.0.0";

    private String connectorMinVersion() {
        return connectorVersion(chat.connectorMinVersion());
    }

    private static String connectorVersion(String value) {
        return value == null || value.isBlank() ? NO_CONNECTOR_VERSION : value;
    }

    private static boolean atLeast(String value, String minimum) {
        if (!value.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+].*)?") || !minimum.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) {
            return false;
        }
        var a = value.split("[-+]")[0].split("\\.");
        var b = minimum.split("\\.");
        for (int i = 0; i < 3; i++) {
            int compare = new BigInteger(a[i]).compareTo(new BigInteger(b[i]));
            if (compare != 0) {
                return compare > 0;
            }
        }
        return true;
    }
}
