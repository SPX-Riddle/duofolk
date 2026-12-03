package com.duofolk.chat.messaging;

import com.duofolk.chat.connection.PresenceService;
import com.duofolk.chat.conversation.ConversationCreation;
import com.duofolk.chat.messaging.dto.WarningRequest;
import com.duofolk.chat.messaging.entity.ChatWarningDO;
import com.duofolk.chat.messaging.mapper.AgentConnectionMapper;
import com.duofolk.chat.messaging.mapper.ChatWarningMapper;
import com.duofolk.chat.user.model.AccountStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.duofolk.chat.messaging.ChatValues.digest;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.text;

@Service
public class ChatAdministration {

    private final ConversationStore db;
    private final ChatAccounts accounts;
    private final ConversationCreation creation;
    private final PresenceService presence;
    private final TurnBridge turns;
    private final ChatWarningMapper warnings;
    private final AgentConnectionMapper connections;

    public ChatAdministration(
            ConversationStore db,
            ChatAccounts accounts,
            ConversationCreation creation,
            PresenceService presence,
            TurnBridge turns,
            ChatWarningMapper warnings,
            AgentConnectionMapper connections) {
        this.db = db;
        this.accounts = accounts;
        this.creation = creation;
        this.presence = presence;
        this.turns = turns;
        this.warnings = warnings;
        this.connections = connections;
    }

    /**
     * Records the warning and posts its notices, to the user and to an Agent's owner, in one transaction. The
     * warning row is the request's idempotency key: a retry with the same content answers the stored operation.
     */
    public Map<String, Object> warn(WarningRequest request) {
        text(request.operationId(), 1, 100);
        text(request.text(), 1, 1000);
        long user = id(request.userId());
        String requestDigest = digest(db.json.writeValueAsString(request));
        String existing = warnings.selectDigest(request.operationId());
        if (existing != null) {
            if (!requestDigest.equals(existing)) {
                throw fail("IDEMPOTENCY_CONFLICT");
            }
            return status(request.operationId());
        }
        var profile = accounts.profiles(List.of(user)).get(user);
        if (profile == null) {
            throw fail("NOT_FOUND");
        }
        if (profile.status() == AccountStatus.DEACTIVATED) {
            throw fail("USER_DEACTIVATED");
        }
        Long owner = profile.owner() == null ? null : id(profile.owner().id());
        Instant issued = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var notices = new ArrayList<ConversationCreation.Notice>();
        notices.add(new ConversationCreation.Notice(
                user, "adminWarning", Map.of("warningId", request.operationId(), "text", request.text()), issued));
        if (owner != null) {
            notices.add(new ConversationCreation.Notice(
                    owner,
                    "agentWarning",
                    Map.of("warningId", request.operationId(), "agentId", Long.toString(user), "text", request.text()),
                    issued));
        }
        var warning = new ChatWarningDO();
        warning.setOperationId(request.operationId());
        warning.setUserId(user);
        warning.setOwnerId(owner);
        warning.setDigest(requestDigest);
        warning.setText(request.text());
        creation.commit(
                () -> creation.prepare(notices),
                prepared -> db.transactions().executeWithoutResult(status -> {
                    if (warnings.insertIgnore(warning) == 1) {
                        creation.write(prepared);
                    } else if (!requestDigest.equals(warnings.lockDigest(request.operationId()))) {
                        throw fail("IDEMPOTENCY_CONFLICT");
                    }
                }));
        return status(request.operationId());
    }

    public Map<String, Object> status(String operation) {
        String state = warnings.selectState(operation);
        if (state == null) {
            throw fail("NOT_FOUND");
        }
        return map("operationId", operation, "status", state);
    }

    public Map<String, Object> agent(long agent) {
        String version = connections.selectConnectorVersion(agent);
        return map(
                "agentId",
                Long.toString(agent),
                "online",
                presence.online(agent),
                "model",
                turns.currentModel(agent),
                "connectorVersion",
                version);
    }
}
