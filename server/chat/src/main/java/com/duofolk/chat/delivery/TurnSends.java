package com.duofolk.chat.delivery;

import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.delivery.entity.AgentTurnDO;
import com.duofolk.chat.delivery.entity.TurnLockDO;
import com.duofolk.chat.delivery.entity.TurnTriggerDO;
import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.model.GroupStatus;
import com.duofolk.chat.messaging.model.MessageStatus;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import static com.duofolk.chat.messaging.ChatValues.fail;

/**
 * Takes a turn's slot and reads what its frame needs in one conversation transaction: the lock reads the group,
 * the Agent's member row, context and connection; one query reads the slot holder and the queue; one reads the
 * trigger with its sender's membership; one reads the history; in a group one reads the other Agents; one update
 * records the send.
 */
final class TurnSends {
    /** Queued turns examined per claim, as many as the sender retries. */
    private static final int CANDIDATES = 20;

    private final TurnRecords records;
    private final ConversationStore db;
    private final DeliveryMappers data;
    private final Clock clock;

    TurnSends(TurnRecords records) {
        this.records = records;
        this.db = records.db;
        this.data = records.data;
        this.clock = records.clock;
    }

    ConversationTurns.Snapshot claim(long agent, String connection, long conversation) {
        var locked = lock(agent, connection, conversation);
        if (locked == null) {
            return null;
        }
        var rows = data.turns().listSendable(conversation, agent, CANDIDATES);
        if (!rows.isEmpty() && rows.getFirst().isInFlight()) {
            return null;
        }
        for (var row : rows) {
            var snapshot = load(locked, row);
            if (snapshot != null) {
                Instant now = clock.instant();
                data.turns().claim(conversation, row.getTurnId(), connection, now);
                row.setInFlight(true);
                row.setSentAt(now);
                row.setSentConnectionId(connection);
                return snapshot;
            }
        }
        return null;
    }

    ConversationTurns.Snapshot resend(long agent, String connection, long conversation, long turn) {
        var locked = lock(agent, connection, conversation);
        if (locked == null) {
            return null;
        }
        var row = records.ownTurn(agent, conversation, turn);
        if (row.getState() != TurnState.QUEUED || !row.isInFlight()) {
            return null;
        }
        var snapshot = load(locked, row);
        if (snapshot == null) {
            records.release(row);
            return null;
        }
        data.turns().markSent(conversation, turn, connection, clock.instant());
        return snapshot;
    }

    /** The lock, or null when another connection replaced this one; that connection sends instead. */
    private TurnLockDO lock(long agent, String connection, long conversation) {
        var locked = data.contexts().lockForSend(conversation, agent);
        if (locked == null) {
            throw fail("NOT_FOUND");
        }
        return connection.equals(locked.getCurrentConnection()) ? locked : null;
    }

    /**
     * The turn's frame data, or null after ending a turn that may no longer run, with the error codes and in the
     * order of {@link TurnRecords#active} and {@link TurnRecords#invalidLocal}.
     */
    private ConversationTurns.Snapshot load(TurnLockDO locked, AgentTurnDO row) {
        if (row.getState().terminal()) {
            return null;
        }
        if (row.getRecoveryGeneration() != records.generation) {
            records.restoreInterrupted(row);
            return null;
        }
        String invalid = beforeTrigger(locked, row);
        if (invalid == null) {
            var conv = locked.getConversation();
            var trigger = data.turns()
                    .selectTrigger(
                            conv.getId(),
                            row.getTriggerMessageId(),
                            row.getTriggerSenderId(),
                            row.getTriggerMembershipId());
            invalid = fromTrigger(locked, row, trigger);
            if (invalid == null) {
                if (locked.getContextKey() == null) {
                    throw fail("NOT_FOUND");
                }
                long start =
                        Math.max(row.getContextFromSeq(), locked.getMember().getVisibleFromSeq());
                var history = data.messages()
                        .listTurnHistory(
                                conv.getId(),
                                start,
                                row.getTriggerSeq(),
                                db.messageCutoff(),
                                row.getAgentId(),
                                TurnPrompts.HISTORY_MESSAGES + 1);
                boolean group = conv.getKind() == ConversationKind.GROUP;
                List<Long> agents = group
                        ? data.members().listOtherAgentIds(conv.getId(), row.getAgentId(), TurnPrompts.GROUP_AGENTS + 1)
                        : List.of();
                return new ConversationTurns.Snapshot(
                        row,
                        conv,
                        group ? locked.getGroupName() : null,
                        trigger.getMessage(),
                        history,
                        agents,
                        locked.getContextKey());
            }
        }
        records.finish(row, TurnState.FAILED, invalid);
        return null;
    }

    private static String beforeTrigger(TurnLockDO locked, AgentTurnDO row) {
        var conv = locked.getConversation();
        var member = locked.getMember();
        if (conv.getKind() == ConversationKind.GROUP && locked.getGroupStatus() != GroupStatus.ACTIVE) {
            return "NOT_MEMBER";
        }
        if (conv.getKind() == ConversationKind.DIRECT && !conv.isRelationshipActive()) {
            return "NOT_FRIENDS";
        }
        if (member == null
                || member.getMembershipId() != row.getMembershipId()
                || member.getVisibleFromSeq() > row.getTriggerSeq()) {
            return "NOT_MEMBER";
        }
        return null;
    }

    private String fromTrigger(TurnLockDO locked, AgentTurnDO row, TurnTriggerDO trigger) {
        if (row.getTriggerSenderId() != null && (trigger == null || trigger.getSenderMembershipId() == null)) {
            return "NOT_MEMBER";
        }
        var message = trigger == null ? null : trigger.getMessage();
        if (message == null
                || message.getStatus() != MessageStatus.NORMAL
                || !message.getSentAt().isAfter(db.messageCutoff())) {
            return "NOT_FOUND";
        }
        return Objects.equals(locked.getContextEpoch(), row.getContextEpoch()) ? null : "INVALID_ARGUMENT";
    }
}
