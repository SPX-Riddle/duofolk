package com.duofolk.chat.delivery;

import com.duofolk.chat.conversation.entity.ConversationDO;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.delivery.entity.AgentContextDO;
import com.duofolk.chat.delivery.entity.AgentContextVersionDO;
import com.duofolk.chat.delivery.entity.AgentTurnDO;
import com.duofolk.chat.delivery.entity.TurnResultLockDO;
import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.model.GroupStatus;
import com.duofolk.common.core.protocol.ProtocolError;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.duofolk.chat.delivery.DeliveryValues.afterCommit;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.map;

/**
 * Turn row operations shared by the delivery classes. Every mutation runs inside the caller's conversation
 * transaction, after its row lock; listener effects run only after commit.
 */
final class TurnRecords {
    private static final ConversationTurns.Listener SILENT = new ConversationTurns.Listener() {
        public void changed(long c, long t) {}

        public void available(long agent) {}

        public void cancelled(long agent, long c, long t, String reason) {}
    };

    final ConversationStore db;
    final DeliveryMappers data;
    final Clock clock;
    final long generation;
    private volatile ConversationTurns.Listener listener = SILENT;

    TurnRecords(ConversationStore db, DeliveryMappers data, Clock clock, long generation) {
        this.db = db;
        this.data = data;
        this.clock = clock;
        this.generation = generation;
    }

    void listen(ConversationTurns.Listener value) {
        listener = value;
    }

    ConversationTurns.Listener listener() {
        return listener;
    }

    AgentTurnDO turn(long conversation, long turn) {
        var row = data.turns().find(conversation, turn);
        if (row == null) {
            throw fail("NOT_FOUND");
        }
        return row;
    }

    AgentTurnDO ownTurn(long agent, long conversation, long turn) {
        var row = turn(conversation, turn);
        if (row.getAgentId() != agent) {
            throw fail("NOT_FOUND");
        }
        return row;
    }

    AgentContextDO context(long conversation, long agent) {
        data.contexts().insertInitial(conversation, agent);
        var row = data.contexts().find(conversation, agent);
        if (row.getContextEpoch() == 1) {
            data.versions()
                    .insertFirstIgnore(conversation, agent, UUID.randomUUID().toString(), clock.instant());
        }
        return row;
    }

    /** The contexts of several Agents, created where missing, keyed by Agent; three statements at most. */
    Map<Long, AgentContextDO> contexts(long conversation, List<Long> agents) {
        data.contexts().insertInitialAll(conversation, agents);
        var result = new LinkedHashMap<Long, AgentContextDO>();
        var first = new ArrayList<AgentContextVersionDO>();
        for (var row : data.contexts().findAll(conversation, agents)) {
            result.put(row.getAgentId(), row);
            if (row.getContextEpoch() == 1) {
                var version = new AgentContextVersionDO();
                version.setAgentId(row.getAgentId());
                version.setContextKey(UUID.randomUUID().toString());
                first.add(version);
            }
        }
        if (!first.isEmpty()) {
            data.versions().insertFirstIgnoreAll(conversation, first, clock.instant());
        }
        return result;
    }

    AgentContextVersionDO version(long conversation, long agent, long epoch) {
        var row = data.versions().find(conversation, agent, epoch);
        if (row == null) {
            throw fail("NOT_FOUND");
        }
        return row;
    }

    boolean dissolved(ConversationDO conv) {
        return conv.getKind() == ConversationKind.GROUP
                && data.groups().selectStatus(conv.getId()) != GroupStatus.ACTIVE;
    }

    /**
     * A cancelled turn keeps its slot until the connector confirms that it stopped. The update applies only to the
     * state version {@code row} shows, so the state it writes is known without a read: when the turn changed
     * since (an acknowledgement takes no conversation lock), it is read again and stopped from there, unless it
     * ended. True when this call stopped it; {@code row} then shows the new state.
     */
    boolean cancel(AgentTurnDO row, String reason) {
        long c = row.getConversationId();
        long t = row.getTurnId();
        var current = row;
        while (!current.getState().terminal()) {
            if (data.turns().cancel(c, t, reason, current.getStateVersion(), clock.instant()) == 1) {
                row.setInFlight(current.isInFlight());
                row.setState(TurnState.CANCELLED);
                row.setStateVersion(current.getStateVersion() + 1);
                row.setCancelReason(reason);
                row.setError(current.getError());
                boolean sent = current.isInFlight();
                long agent = current.getAgentId();
                var stopped = row;
                var target = listener;
                afterCommit(() -> {
                    target.updated(stopped);
                    if (sent) {
                        target.cancelled(agent, c, t, reason);
                    }
                });
                return true;
            }
            current = turn(c, t);
        }
        return false;
    }

    /**
     * Stops those of these turns of the conversation that have not ended, inside the caller's conversation
     * transaction: a read of the candidates' current rows that locks them, then one update, however many there are.
     * Their listeners run after the commit, as {@link #cancel}'s do.
     */
    void cancelAll(long conversation, List<AgentTurnDO> candidates, String reason) {
        if (candidates.isEmpty()) {
            return;
        }
        var locked = data.turns()
                .lockUnfinished(
                        conversation,
                        candidates.stream().map(AgentTurnDO::getTurnId).toList());
        if (locked.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        data.turns()
                .cancelLocked(
                        conversation,
                        locked.stream().map(AgentTurnDO::getTurnId).toList(),
                        reason,
                        now);
        for (var row : locked) {
            row.setState(TurnState.CANCELLED);
            row.setStateVersion(row.getStateVersion() + 1);
            row.setCancelReason(reason);
            row.setResolvedAt(now);
            row.setUpdatedAt(now);
        }
        var target = listener;
        afterCommit(() -> target.cancelledAll(locked, reason));
    }

    /**
     * Recall also makes unreadable the private thinking of the turn it answered and of the turns it started that
     * have no reply; a reply keeps its turn's thinking readable to whoever sees it.
     */
    void cancelTrigger(long conversation, long trigger, String reason) {
        cancelAll(conversation, data.turns().listOpenByTrigger(conversation, trigger), reason);
        data.thinking().deleteForMessage(conversation, trigger);
        data.turns().clearModelForTrigger(conversation, trigger);
    }

    /** A removed membership never runs or triggers turns up to the current message. */
    void cancelMembership(long conversation, long user, long membership) {
        long through = db.lock(conversation).getLastSeq();
        data.fences().raise(conversation, user, membership, through);
        cancelAll(conversation, data.turns().listOpenForMembership(conversation, user, membership), "agentRemoved");
    }

    void finish(AgentTurnDO row, TurnState state, String error) {
        long c = row.getConversationId();
        long t = row.getTurnId();
        String value = error == null
                ? null
                : db.json.writeValueAsString(map("code", ProtocolError.valueOf(error).code, "message", error));
        data.turns().finish(c, t, state, value, clock.instant());
        var target = listener;
        afterCommit(() -> target.changed(c, t));
    }

    /** Frees the conversation's slot so the next queued turn can be sent. */
    void release(AgentTurnDO row) {
        long agent = row.getAgentId();
        if (data.turns().release(row.getConversationId(), row.getTurnId()) == 1) {
            var target = listener;
            afterCommit(() -> target.available(agent));
        }
    }

    /** Applies the connector's report for one in-flight turn; true when the slot became free. */
    boolean reconcile(AgentTurnDO row, String connection, boolean held, Instant ackedBefore) {
        if (!row.isInFlight()) {
            return false;
        }
        if (held) {
            data.turns().moveConnection(row.getConversationId(), row.getTurnId(), connection);
            return false;
        }
        Instant received = row.getReceivedAt();
        if (received == null) {
            if (!row.getState().terminal()) {
                if (ackedBefore != null) {
                    return false; // the resend timer covers it
                }
                // Due for an immediate resend on the new connection.
                data.turns()
                        .markSent(
                                row.getConversationId(),
                                row.getTurnId(),
                                connection,
                                clock.instant().minusSeconds(DeliveryValues.RESEND_SECONDS));
                return false;
            }
            if (ackedBefore != null && !row.getSentAt().isBefore(ackedBefore)) {
                return false;
            }
        } else if (ackedBefore != null && !received.isBefore(ackedBefore)) {
            return false;
        }
        if (!row.getState().terminal()) {
            finish(row, TurnState.FAILED, "CONNECTOR_RESTARTED");
        }
        release(row);
        return true;
    }

    boolean active(AgentTurnDO row, ConversationDO conv) {
        if (row.getState().terminal()) {
            return false;
        }
        if (row.getRecoveryGeneration() != generation) {
            restoreInterrupted(row);
            return false;
        }
        String invalid = invalidLocal(row, conv);
        if (invalid != null) {
            finish(row, TurnState.FAILED, invalid);
            return false;
        }
        return true;
    }

    /** {@link #active(AgentTurnDO, ConversationDO)} for a turn read for its result, from what that read found. */
    boolean active(TurnResultLockDO row) {
        if (row.getState().terminal()) {
            return false;
        }
        if (row.getRecoveryGeneration() != generation) {
            restoreInterrupted(row);
            return false;
        }
        String invalid = invalidLocal(row);
        if (invalid != null) {
            finish(row, TurnState.FAILED, invalid);
            return false;
        }
        return true;
    }

    /** {@link #invalidLocal(AgentTurnDO, ConversationDO)} with the same reasons in the same order. */
    String invalidLocal(TurnResultLockDO row) {
        if (row.getConversationKind() == ConversationKind.GROUP && row.getGroupStatus() != GroupStatus.ACTIVE) {
            return "NOT_MEMBER";
        }
        if (row.getConversationKind() == ConversationKind.DIRECT && !row.isRelationshipActive()) {
            return "NOT_FRIENDS";
        }
        if (!row.isAgentMember() || !row.isSenderMember()) {
            return "NOT_MEMBER";
        }
        if (!row.isTriggerLive()) {
            return "NOT_FOUND";
        }
        return row.getCurrentEpoch() != null && row.getCurrentEpoch() == row.getContextEpoch()
                ? null
                : "INVALID_ARGUMENT";
    }

    void restoreInterrupted(AgentTurnDO row) {
        finish(row, TurnState.FAILED, "RESTORE_INTERRUPTED");
        release(row);
    }

    /** The local reasons a turn may no longer run; remote account state is checked by DeliveryBridge. */
    String invalidLocal(AgentTurnDO row, ConversationDO conv) {
        long c = row.getConversationId();
        long agent = row.getAgentId();
        if (dissolved(conv)) {
            return "NOT_MEMBER";
        }
        if (conv.getKind() == ConversationKind.DIRECT && !conv.isRelationshipActive()) {
            return "NOT_FRIENDS";
        }
        if (data.members().countMembershipVisibleAt(c, agent, row.getMembershipId(), row.getTriggerSeq()) == 0) {
            return "NOT_MEMBER";
        }
        if (row.getTriggerSenderId() != null
                && data.members().countMembership(c, row.getTriggerSenderId(), row.getTriggerMembershipId()) == 0) {
            return "NOT_MEMBER";
        }
        if (data.messages().countLive(c, row.getTriggerMessageId(), db.messageCutoff()) == 0) {
            return "NOT_FOUND";
        }
        var context = data.contexts().find(c, agent);
        return context != null
                        && context.getContextEpoch() == row.getContextEpoch()
                        && row.getRecoveryGeneration() == generation
                ? null
                : "INVALID_ARGUMENT";
    }
}
