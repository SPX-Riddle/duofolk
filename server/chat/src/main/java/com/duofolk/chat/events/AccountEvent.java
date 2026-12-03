package com.duofolk.chat.events;

import com.duofolk.chat.conversation.ConversationCreation;
import com.duofolk.chat.user.model.AccountStatus;
import com.duofolk.common.core.UtcTimestamp;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

record AccountEvent(String id, String type, Instant occurredAt, JsonNode payload) {
    static AccountEvent parse(String body, JsonMapper json) {
        if (body == null || body.getBytes(StandardCharsets.UTF_8).length > 1048576) {
            throw new IllegalArgumentException("Invalid account event size");
        }
        var value = json.readTree(body);
        String id = text(value, "eventId", 128);
        String type = text(value, "type", 128);
        String aggregate = text(value, "aggregateType", 128);
        long aggregateId = id(value, "aggregateId");
        long version = id(value, "aggregateVersion");
        if (!value.path("schemaVersion").isIntegralNumber()
                || !value.path("schemaVersion").canConvertToInt()
                || value.path("schemaVersion").asInt() != 1
                || !value.path("data").isObject()) {
            throw new IllegalArgumentException("Unsupported account envelope");
        }
        var data = value.path("data");
        switch (type) {
            case "FriendAdded", "FriendRemoved" -> {
                if (!aggregate.equals("user")
                        || id(data, "userId") != aggregateId
                        || id(data, "friendId") == aggregateId
                        || positive(data, "userVersion") != version) {
                    throw new IllegalArgumentException("Inconsistent relationship event");
                }
                positive(data, "friendVersion");
            }
            case "AgentCreated" -> {
                if (!aggregate.equals("agent")
                        || id(data, "agentId") != aggregateId
                        || id(data, "ownerId") == aggregateId) {
                    throw new IllegalArgumentException("Inconsistent Agent event");
                }
            }
            case "UserRegistered" -> {
                if (!aggregate.equals("user") || id(data, "userId") != aggregateId) {
                    throw new IllegalArgumentException("Inconsistent user event");
                }
            }
            case "FriendRequestCreated", "FriendRequestAccepted" -> {
                if (!aggregate.equals("friendRequest")
                        || id(data, "requestId") != aggregateId
                        || id(data, "fromId") == id(data, "toId")) {
                    throw new IllegalArgumentException("Invalid friend request event");
                }
            }
            case "AgentStatusChanged" -> {
                if (!aggregate.equals("agent")
                        || id(data, "agentId") != aggregateId
                        || id(data, "ownerId") == aggregateId
                        || AccountStatus.from(text(data, "status", 16)) == null) {
                    throw new IllegalArgumentException("Invalid Agent status event");
                }
                if (AccountStatus.DEACTIVATED.value().equals(data.path("status").asText())) {
                    text(data, "operationId", 128);
                }
            }
            case "UserDeactivated", "ProfileUpdated", "UserStatusChanged", "SessionRevoked" -> {
                if (!aggregate.equals("user") || id(data, "userId") != aggregateId) {
                    throw new IllegalArgumentException("Inconsistent account target");
                }
                if (type.equals("UserStatusChanged") && AccountStatus.from(text(data, "status", 16)) == null) {
                    throw new IllegalArgumentException("Invalid user status");
                }
                if (type.equals("SessionRevoked")) {
                    if (data.has("authorizationVersion")) {
                        if (positive(data, "authorizationVersion") != version) {
                            throw new IllegalArgumentException("Inconsistent authorization version");
                        }
                        if (data.has("retainedCredentialId")) {
                            text(data, "retainedCredentialId", 128);
                        }
                    } else {
                        text(data, "credentialId", 128);
                        text(data, "generation", 128);
                    }
                }
            }
            default -> {
                /* Kept without effects until a version that handles the type. */
            }
        }
        return new AccountEvent(id, type, UtcTimestamp.parse(text(value, "occurredAt", 19)), value);
    }

    /** A {@code FriendAdded} or {@code FriendRemoved} for the normalized pair, with each user's version. */
    ConversationCreation.Friendship friendship() {
        long user = dataId("userId");
        long friend = dataId("friendId");
        boolean added = type.equals("FriendAdded");
        return new ConversationCreation.Friendship(
                Math.min(user, friend),
                Math.max(user, friend),
                dataVersion(user < friend ? "userVersion" : "friendVersion"),
                dataVersion(user < friend ? "friendVersion" : "userVersion"),
                added,
                added ? null : user,
                occurredAt);
    }

    JsonNode data() {
        return payload.path("data");
    }

    long aggregateId() {
        return Long.parseLong(payload.path("aggregateId").asText());
    }

    long version() {
        return Long.parseLong(payload.path("aggregateVersion").asText());
    }

    /** A decimal ID field of the data, validated by {@link #parse}. */
    long dataId(String field) {
        return id(data(), field);
    }

    /** A numeric version field of the data, validated by {@link #parse}. */
    long dataVersion(String field) {
        return positive(data(), field);
    }

    private static String text(JsonNode value, String field, int max) {
        var node = value.path(field);
        if (!node.isString() || node.asText().isBlank() || node.asText().length() > max) {
            throw new IllegalArgumentException("Invalid account event field: " + field);
        }
        return node.asText();
    }

    private static long id(JsonNode value, String field) {
        String valueText = text(value, field, 19);
        if (!valueText.matches("[1-9][0-9]*")) {
            throw new IllegalArgumentException("Invalid event ID/version");
        }
        return Long.parseLong(valueText);
    }

    private static long positive(JsonNode value, String field) {
        var node = value.path(field);
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.asLong() < 1) {
            throw new IllegalArgumentException("Invalid relationship version");
        }
        return node.asLong();
    }
}
