package com.duofolk.chat.delivery;

import com.duofolk.chat.delivery.entity.AgentTurnDO;
import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.user.model.UserType;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.duofolk.chat.messaging.ChatValues.map;

/** Rechecks the viewer at query and push time; transport authorization alone is insufficient. */
final class TurnViews {
    private final ConversationStore db;
    private final DeliveryMappers data;

    TurnViews(ConversationStore db, DeliveryMappers data) {
        this.db = db;
        this.data = data;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String value) {
        return db.json.readValue(value, Map.class);
    }

    List<Map<String, Object>> states(long c, long viewer, List<String> turnIds, List<String> messageIds) {
        if (turnIds.isEmpty() && messageIds.isEmpty()) {
            return List.of();
        }
        return data
                .turns()
                .listForViewer(c, viewer, new LinkedHashSet<>(turnIds), new LinkedHashSet<>(messageIds))
                .stream()
                .filter(row -> visible(row, viewer))
                .map(row -> state(row, viewer))
                .toList();
    }

    boolean visible(AgentTurnDO row, long viewer) {
        return row.getTriggerSenderType() == UserType.HUMAN
                && Objects.equals(row.getTriggerSenderId(), viewer)
                && triggerVisible(row, viewer);
    }

    /** Whether the viewer can see the message that triggered the turn, whoever sent it. */
    boolean triggerVisible(AgentTurnDO row, long viewer) {
        return data.messages()
                        .countVisibleTo(viewer, row.getConversationId(), row.getTriggerMessageId(), db.messageCutoff())
                > 0;
    }

    Map<String, Object> state(AgentTurnDO row, long viewer) {
        var value = state(
                row.getConversationId(),
                row.getTurnId(),
                row.getAgentId(),
                row.getTriggerMessageId(),
                row.getState(),
                row.getStateVersion());
        if (Objects.equals(row.getOwnerId(), viewer) && row.getError() != null) {
            value.put("error", readMap(row.getError()));
        }
        return value;
    }

    /** The state as the trigger's sender sees it, for a turn without an error. */
    static Map<String, Object> state(
            long conversation, long turn, long agent, long trigger, TurnState state, long version) {
        return map(
                "conversationId",
                Long.toString(conversation),
                "turnId",
                Long.toString(turn),
                "agentId",
                Long.toString(agent),
                "triggerMessageId",
                Long.toString(trigger),
                "state",
                state.value(),
                "stateVersion",
                version);
    }
}
