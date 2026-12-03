package com.duofolk.chat.delivery;

import com.duofolk.chat.connection.ConnectionRoutes;
import com.duofolk.chat.conversation.entity.ConversationDO;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.delivery.entity.AgentTurnDO;
import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.MessageService;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.user.UserProfile;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.duofolk.chat.delivery.DeliveryValues.RESEND_SECONDS;
import static com.duofolk.chat.delivery.DeliveryValues.insideTransaction;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;

/**
 * Conversation-owned turn state. Each Agent and conversation has at most one
 * turn in flight; later turns wait here in order. Account snapshots must be
 * prepared before acquiring locks, and pushes run only after commit.
 *
 * <p>Methods without {@code @Transactional} that mutate state join the caller's conversation transaction.
 */
@Component
public class ConversationTurns {
    public record Snapshot(
            AgentTurnDO turn,
            ConversationDO conversation,
            String groupName,
            MessageDO message,
            List<MessageDO> history,
            List<Long> groupAgents,
            String contextKey) {}
    /** Post-commit effects; the worker pushes frames and wakes the Agent's connection. */
    public interface Listener {
        void changed(long conversation, long turn);

        /** A turn's state just changed to this row's, as its transaction wrote it; the default reads it back. */
        default void updated(AgentTurnDO turn) {
            changed(turn.getConversationId(), turn.getTurnId());
        }

        /** A turn was just created as this row; the default reads it back. */
        default void created(AgentTurnDO turn) {
            changed(turn.getConversationId(), turn.getTurnId());
        }

        void available(long agent);

        /**
         * A turn was queued in the conversation. {@code routes} are the Agent's connections as fanout read them
         * before the commit, or null when they were not read.
         */
        default void available(long agent, long conversation, List<ConnectionRoutes.Route> routes) {
            available(agent);
        }

        void cancelled(long agent, long conversation, long turn, String reason);

        /** Turns of one conversation one transaction stopped, as it wrote them; the default tells each alone. */
        default void cancelledAll(List<AgentTurnDO> turns, String reason) {
            for (var turn : turns) {
                updated(turn);
                if (turn.isInFlight()) {
                    cancelled(turn.getAgentId(), turn.getConversationId(), turn.getTurnId(), reason);
                }
            }
        }
    }

    private final ConversationStore db;
    private final DeliveryMappers data;
    private final Clock clock;
    private final TurnRecords records;
    private final TurnViews views;
    private final TurnContexts contexts;
    private final TurnOutcomes outcomes;
    private final TurnTriggers triggers;
    private final TurnSends sends;
    private final ObjectProvider<MessageService> messages;

    @Autowired
    public ConversationTurns(
            ConversationStore db,
            DeliveryMappers data,
            @Value("${duofolk.recovery-generation}") long generation,
            ObjectProvider<MessageService> messages) {
        this(db, data, Clock.systemUTC(), generation, messages);
    }

    public ConversationTurns(
            ConversationStore db,
            DeliveryMappers data,
            Clock clock,
            long generation,
            ObjectProvider<MessageService> messages) {
        if (generation < 0) {
            throw new IllegalArgumentException("Invalid recovery generation");
        }
        this.db = db;
        this.data = data;
        this.clock = clock;
        this.records = new TurnRecords(db, data, clock, generation);
        this.views = new TurnViews(db, data);
        this.contexts = new TurnContexts(records);
        this.outcomes = new TurnOutcomes(records, messages);
        this.triggers = new TurnTriggers(records);
        this.sends = new TurnSends(records);
        this.messages = messages;
    }

    public void listen(Listener value) {
        records.listen(value);
    }

    /** Starts the turns a published message triggers; joins the fanout transaction. */
    public void fanout(
            long conversation,
            MessageDO message,
            List<ConversationMemberDO> members,
            Map<Long, UserProfile> profiles,
            Map<Long, List<ConnectionRoutes.Route>> routes) {
        insideTransaction();
        triggers.fanout(conversation, message, members, profiles, routes);
    }

    /** The state a viewer sees, from a row already in memory. */
    public Map<String, Object> state(AgentTurnDO row, long viewer) {
        return views.state(row, viewer);
    }

    public AgentTurnDO turn(long conversation, long turn) {
        return records.turn(conversation, turn);
    }

    public void cancelMessage(long conversation, long trigger, String reason) {
        insideTransaction();
        records.cancelTrigger(conversation, trigger, reason);
    }

    public void cancelMember(long conversation, long user, long membership, String reason) {
        insideTransaction();
        records.cancelMembership(conversation, user, membership);
    }

    public void cancelConversation(long conversation, String reason) {
        insideTransaction();
        records.cancelAll(conversation, data.turns().listOpenByConversation(conversation), "agentRemoved");
    }

    /** Ends the unfinished turns of every Agent the owner has, in one transaction per conversation. */
    public void cancelOwnedBy(long owner, String reason) {
        var byConversation = new LinkedHashMap<Long, List<AgentTurnDO>>();
        for (var row : data.turns().listUnfinishedForOwner(owner)) {
            byConversation
                    .computeIfAbsent(row.getConversationId(), c -> new ArrayList<>())
                    .add(row);
        }
        // The turns' owner never changes, so the candidates of the first read are the owner's.
        byConversation.forEach((conversation, rows) -> db.transactions().executeWithoutResult(status -> {
            db.lock(conversation);
            records.cancelAll(conversation, rows, reason);
        }));
    }

    /**
     * The trigger's sender stops a turn, without a transaction or a lock: one conditional update decides whether the
     * stop or the turn's own end came first, and the answer is the state that update wrote.
     */
    public Map<String, Object> cancel(ChatActor actor, Map<String, Object> request) {
        actor.human();
        long c = id(TurnResults.string(request, "conversationId"));
        long t = id(TurnResults.string(request, "turnId"));
        var row = records.turn(c, t);
        if (!views.visible(row, actor.id())) {
            // A member who can see the trigger learns why; anyone else cannot tell the turn exists.
            boolean member =
                    !Objects.equals(row.getTriggerSenderId(), actor.id()) && views.triggerVisible(row, actor.id());
            throw fail(member ? "NOT_TURN_SENDER" : "NOT_FOUND");
        }
        var current = row;
        if (!records.cancel(row, "senderRequested") && !row.getState().terminal()) {
            // It ended meanwhile; answer with how.
            current = records.turn(c, t);
        }
        return map(
                "conversationId",
                Long.toString(c),
                "turnId",
                Long.toString(t),
                "state",
                current.getState().value(),
                "stateVersion",
                current.getStateVersion());
    }

    /**
     * Starts a new context for the actor's Agents; joins the caller's transaction and takes its one lock. The
     * notice takes {@code seq}, taken before the transaction.
     */
    public Map<String, Object> reset(
            ChatActor actor, long conversation, String request, Map<Long, UserProfile> profiles, long seq) {
        insideTransaction();
        return contexts.reset(actor, conversation, request, profiles, seq);
    }

    @Transactional
    public Snapshot snapshot(long conversation, long turn) {
        var conv = db.lock(conversation);
        var row = records.turn(conversation, turn);
        if (!records.active(row, conv)) {
            return null;
        }
        var message = data.messages().selectMessage(conversation, row.getTriggerMessageId());
        var version = records.version(conversation, row.getAgentId(), row.getContextEpoch());
        var member = db.member(conversation, row.getAgentId());
        long start = Math.max(row.getContextFromSeq(), member.getVisibleFromSeq());
        var history = data.messages()
                .listTurnHistory(
                        conversation,
                        start,
                        row.getTriggerSeq(),
                        db.messageCutoff(),
                        row.getAgentId(),
                        TurnPrompts.HISTORY_MESSAGES + 1);
        boolean group = conv.getKind() == ConversationKind.GROUP;
        String groupName = group ? data.groups().selectName(conversation) : null;
        List<Long> agents = group
                ? data.members().listOtherAgentIds(conversation, row.getAgentId(), TurnPrompts.GROUP_AGENTS + 1)
                : List.of();
        return new Snapshot(row, conv, groupName, message, history, agents, version.getContextKey());
    }

    @Transactional
    public void invalidate(long conversation, long turn, String error) {
        db.lock(conversation);
        var row = records.turn(conversation, turn);
        if (!row.getState().terminal()) {
            records.finish(row, TurnState.FAILED, error);
        }
        records.release(row);
    }

    /**
     * Takes the conversation's slot for the next queued turn of this Agent, records it as sent on this connection
     * and reads what its frame needs, in one transaction. Turns that may no longer run end on the way. Returns null
     * while another turn holds the slot, when nothing is queued, or when another connection replaced this one.
     */
    @Transactional
    public Snapshot claimNext(long agent, String connection, long conversation) {
        return sends.claim(agent, connection, conversation);
    }

    /** Records a resend of an unacknowledged turn and reads its frame; null when it may no longer be sent here. */
    @Transactional
    public Snapshot resend(long agent, String connection, long conversation, long turn) {
        return sends.resend(agent, connection, conversation, turn);
    }

    /**
     * The acknowledgement of a turn that is still as it was sent, at {@code stateVersion}: one conditional update.
     * False when the turn changed since or is not this Agent's; {@link #ack} then decides from the row.
     */
    public boolean acknowledgeQueued(long agent, String connection, long conversation, long turn, long stateVersion) {
        return data.turns().acknowledgeQueued(conversation, turn, agent, stateVersion, connection, clock.instant())
                == 1;
    }

    /**
     * From the acknowledgement on, the turn may have executed and is never sent again. The update is conditional,
     * so no lock is needed: a stop or a release that wins leaves it nothing to change.
     */
    public void ack(long agent, String connection, long conversation, long turn) {
        var row = records.ownTurn(agent, conversation, turn);
        if (!row.isInFlight()) {
            throw fail("INVALID_MESSAGE");
        }
        if (row.getReceivedAt() != null) {
            return;
        }
        if (data.turns().acknowledge(conversation, turn, connection, clock.instant()) == 1
                && row.getState() == TurnState.QUEUED) {
            records.listener().changed(conversation, turn);
        }
    }

    /**
     * Stores the one outcome of a turn and frees its slot. A turn that already
     * ended (for example after a stop) only releases the slot; its late reply is
     * not published.
     */
    @Transactional
    public Map<String, Object> result(
            long agent,
            long conversation,
            long turn,
            TurnResults.Result result,
            Map<Long, UserProfile> displayProfiles,
            long replySeq) {
        return outcomes.result(agent, conversation, turn, result, displayProfiles, replySeq);
    }

    /** A turn changed between its result's read and its outcome's update; the result's transaction rolls back. */
    public static final class TurnChanged extends RuntimeException {
        public TurnChanged() {
            super("The turn changed while its result was recorded", null, false, false);
        }
    }

    /** The number of a turn's reply, taken before the transaction of {@link #result} begins. */
    public long replySeq(long conversation) {
        return messages.getObject().nextSeq(conversation);
    }

    /** After {@link MessageService.SequenceTaken}: raises the conversation's counter above the stored numbers. */
    public void recoverSeq(long conversation) {
        messages.getObject().recoverSeq(conversation);
    }

    /** In-flight turns of the Agent, for reconnect reconciliation. */
    public List<AgentTurnDO> inFlight(long agent) {
        return data.turns().listInFlight(agent);
    }

    /**
     * Applies the connector's report for one in-flight turn. An unacknowledged
     * turn is moved to this connection and sent again; an acknowledged turn the
     * connector no longer holds was lost and ends; a held turn keeps running.
     * Returns true when the conversation's slot became free.
     */
    @Transactional
    public boolean reconcile(
            long agent, String connection, long conversation, long turn, boolean held, Instant ackedBefore) {
        db.lock(conversation);
        return records.reconcile(records.ownTurn(agent, conversation, turn), connection, held, ackedBefore);
    }

    /** Queued turns of Agents that have been offline for at least the grace period. */
    public List<AgentTurnDO> waiting(Instant createdBefore) {
        return data.turns().listWaiting(createdBefore);
    }

    /** The Agent stayed offline while the turn waited; it is never sent. */
    @Transactional
    public void undelivered(long conversation, long turn) {
        db.lock(conversation);
        var row = records.turn(conversation, turn);
        if (row.getState() == TurnState.QUEUED && row.getReceivedAt() == null) {
            records.finish(row, TurnState.UNDELIVERED, null);
        }
    }

    /** Cancelled turns whose connector has not confirmed the stop, for resending cancelTurn. */
    public List<AgentTurnDO> unconfirmedStops(Instant updatedBefore) {
        return data.turns().listUnconfirmedStops(updatedBefore);
    }

    /** Agents with queued turns, for waking their connections. */
    public List<Long> queuedAgents() {
        return data.turns().listQueuedAgents();
    }

    /** Conversations where this Agent has a queued turn, or a sent turn due for resending. */
    public List<Long> pendingConversations(long agent) {
        return data.turns().listPendingConversations(agent);
    }

    public List<AgentTurnDO> dueResends(long agent, String connection) {
        return data.turns().listDueResends(agent, connection, clock.instant().minusSeconds(RESEND_SECONDS));
    }

    /** Facts needed to forward live events without touching the database again. */
    public AgentTurnDO route(long agent, long conversation, long turn) {
        var row = data.turns().find(conversation, turn);
        if (row == null
                || row.getAgentId() != agent
                || !row.isInFlight()
                || row.getState().terminal()) {
            return null;
        }
        return row;
    }

    public void validateUpload(long c, long agent, long t) {
        insideTransaction();
        var conv = db.lock(c);
        var row = records.ownTurn(agent, c, t);
        if (row.getState().terminal() || !row.isInFlight() || records.invalidLocal(row, conv) != null) {
            throw fail("FORBIDDEN");
        }
    }

    /** Unresolved turns from a restored backup; {@link #endInterrupted} ends each one. */
    public List<AgentTurnDO> interrupted() {
        return data.turns().listInterrupted(records.generation);
    }

    @Transactional
    public void endInterrupted(long conversation, long turn) {
        db.lock(conversation);
        var row = records.turn(conversation, turn);
        if (!row.getState().terminal() && row.getRecoveryGeneration() != records.generation) {
            records.restoreInterrupted(row);
        }
    }

    public List<Map<String, Object>> states(long c, long viewer, List<String> turnIds, List<String> messageIds) {
        return views.states(c, viewer, turnIds, messageIds);
    }

    public Map<String, Object> state(long c, long t, long viewer) {
        var row = records.turn(c, t);
        return views.visible(row, viewer) ? views.state(row, viewer) : null;
    }

    /**
     * Routing is asynchronous: recheck after a queued frame crosses Redis or a replica boundary. A read, without a
     * transaction or a lock: one statement reads the turn with whether it may still run. A turn that may not is
     * ended here, so the next queued turn need not wait for the resend to find out.
     */
    public boolean allowsAgentPush(long agent, Map<String, Object> frame) {
        var payload = TurnResults.object(frame.get("data"));
        String type = frame.get("type").toString();
        long c = id(
                type.equals("turn")
                        ? TurnResults.object(payload.get("conversation"))
                                .get("id")
                                .toString()
                        : payload.get("conversationId").toString());
        long t = id(payload.get("turnId").toString());
        if (type.equals("cancelTurn")) {
            var row = records.ownTurn(agent, c, t);
            return row.isInFlight()
                    && row.getState() == TurnState.CANCELLED
                    && Objects.equals(row.getCancelReason(), payload.get("reason"));
        }
        var row = data.turns().findForResult(c, t, db.messageCutoff());
        if (row == null || row.getAgentId() != agent) {
            throw fail("NOT_FOUND");
        }
        if (!row.isInFlight() || row.getState() != TurnState.QUEUED || !records.active(row)) {
            return false;
        }
        return Objects.equals(
                records.version(c, agent, row.getContextEpoch()).getContextKey(), payload.get("contextKey"));
    }
}
