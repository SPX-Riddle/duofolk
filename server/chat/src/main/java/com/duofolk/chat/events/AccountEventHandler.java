package com.duofolk.chat.events;

import com.duofolk.chat.conversation.ConversationCreation;
import com.duofolk.chat.events.entity.ChatAccountEventDO;
import com.duofolk.chat.events.mapper.ChatAccountEventMapper;
import com.duofolk.chat.events.model.AccountEventState;
import com.duofolk.chat.messaging.ConversationStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

/**
 * Applies one received account event (09 section 5.5). Its row in {@code chat_account_event} and its effects
 * commit in one transaction, and cross-service reads happen before it; a replay finds the row and changes nothing.
 * The caller acknowledges the broker message only after this returns, so a failure is delivered again.
 */
@Service
public class AccountEventHandler {
    private final ChatAccountEventMapper events;
    private final ConversationCreation creation;
    private final AccountLifecycleEffects lifecycle;
    private final ConversationStore db;
    private final JsonMapper json;
    private final long generation;

    public AccountEventHandler(
            ChatAccountEventMapper events,
            ConversationCreation creation,
            AccountLifecycleEffects lifecycle,
            ConversationStore db,
            JsonMapper json,
            @Value("${duofolk.recovery-generation}") long generation) {
        if (generation < 0) {
            throw new IllegalArgumentException("Invalid recovery generation");
        }
        this.events = events;
        this.creation = creation;
        this.lifecycle = lifecycle;
        this.db = db;
        this.json = json;
        this.generation = generation;
    }

    /**
     * Applies the event and returns its ID when it opened an account cleanup whose batches are still to run, or
     * null. Throws when the message is not an account event for this chat, or when applying it failed.
     */
    public String handle(String body, Map<String, String> properties) {
        String task = properties.get("taskId");
        if (task == null
                || !task.matches("[A-Za-z0-9_-]{1,128}")
                || !"account-event".equals(properties.get("purpose"))
                || !"chat".equals(properties.get("target"))
                || !Long.toString(generation).equals(properties.get("recoveryGeneration"))) {
            throw new IllegalArgumentException("Invalid account task destination or generation");
        }
        var event = AccountEvent.parse(body, json);
        switch (event.type()) {
            case "FriendAdded", "FriendRemoved" -> friendship(event, row(task, event, AccountEventState.COMPLETED));
            case "AgentCreated" ->
                notice(task, event, event.dataId("ownerId"), "agentCreated", Map.of("agentId", id(event, "agentId")));
            case "FriendRequestCreated" ->
                notice(task, event, event.dataId("toId"), "friendRequestCreated", request(event));
            case "FriendRequestAccepted" ->
                notice(
                        task,
                        event,
                        event.dataId("fromId"),
                        "friendRequestAccepted",
                        Map.of("requestId", id(event, "requestId")));
            // A system conversation is created on its first notice; profiles are read when needed.
            case "UserRegistered", "ProfileUpdated" -> {}
            case "SessionRevoked" -> lifecycle.revoked(event);
            case "UserStatusChanged", "UserDeactivated", "AgentStatusChanged" -> {
                return lifecycle.start(event, row(task, event, AccountEventState.LIFECYCLE)) ? event.id() : null;
            }
            // Kept for a version that handles the type; one statement, no transaction.
            default -> events.insertReceived(row(task, event, AccountEventState.DEFERRED));
        }
        return null;
    }

    private void friendship(AccountEvent event, ChatAccountEventDO row) {
        var friendship = event.friendship();
        creation.commit(
                () -> creation.prepare(friendship),
                prepared -> db.transactions().executeWithoutResult(status -> {
                    if (events.insertReceived(row) == 1) {
                        creation.write(prepared);
                    }
                }));
    }

    private void notice(String task, AccountEvent event, long user, String type, Map<String, String> params) {
        var row = row(task, event, AccountEventState.COMPLETED);
        var notices = List.of(new ConversationCreation.Notice(user, type, params, event.occurredAt()));
        creation.commit(
                () -> creation.prepare(notices),
                prepared -> db.transactions().executeWithoutResult(status -> {
                    if (events.insertReceived(row) == 1) {
                        creation.write(prepared);
                    }
                }));
    }

    private static String id(AccountEvent event, String field) {
        return Long.toString(event.dataId(field));
    }

    /** What the recipient, or the Agent deciding for its owner, needs to judge the request: who sent it and why. */
    private static Map<String, String> request(AccountEvent event) {
        var message = event.data().path("message");
        return Map.of(
                "requestId",
                id(event, "requestId"),
                "fromId",
                id(event, "fromId"),
                "message",
                message.isString() ? message.asText() : "");
    }

    private ChatAccountEventDO row(String task, AccountEvent event, AccountEventState state) {
        var row = new ChatAccountEventDO();
        row.setTaskId(task);
        row.setEventId(event.id());
        row.setEventType(event.type());
        row.setPayload(json.writeValueAsString(event.payload()));
        row.setRecoveryGeneration(generation);
        row.setState(state);
        return row;
    }
}
