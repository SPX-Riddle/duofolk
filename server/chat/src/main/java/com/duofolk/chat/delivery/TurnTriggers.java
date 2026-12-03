package com.duofolk.chat.delivery;

import com.duofolk.chat.connection.ConnectionRoutes;
import com.duofolk.chat.conversation.entity.ConversationDO;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.delivery.entity.AgentTurnDO;
import com.duofolk.chat.delivery.entity.TurnLockDO;
import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.model.GroupStatus;
import com.duofolk.chat.messaging.model.MessageKind;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.model.AccountStatus;
import com.duofolk.chat.user.model.UserType;
import org.springframework.dao.DuplicateKeyException;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.duofolk.chat.delivery.DeliveryValues.afterCommit;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;

/** Creates the turns a published message triggers, inside the fanout's conversation transaction. */
final class TurnTriggers {
    private final TurnRecords records;
    private final ConversationStore db;
    private final DeliveryMappers data;
    private final Clock clock;

    TurnTriggers(TurnRecords records) {
        this.records = records;
        this.db = records.db;
        this.data = records.data;
        this.clock = records.clock;
    }

    void fanout(
            long conversation,
            MessageDO message,
            List<ConversationMemberDO> members,
            Map<Long, UserProfile> profiles,
            Map<Long, List<ConnectionRoutes.Route>> routes) {
        var agents = members.stream()
                .filter(m -> m.getUserType() != UserType.HUMAN)
                .map(ConversationMemberDO::getUserId)
                .toList();
        if (agents.isEmpty()) {
            return;
        }
        // One statement locks the conversation and reads its group status and each Agent's current context.
        var locked = data.contexts().lockForTurns(conversation, agents);
        if (locked.isEmpty()) {
            throw fail("NOT_FOUND");
        }
        var conv = locked.getFirst().getConversation();
        if (message.getStatus() != MessageStatus.NORMAL
                || !message.getSentAt().isAfter(db.messageCutoff())
                || conv.getKind() == ConversationKind.GROUP
                        && locked.getFirst().getGroupStatus() != GroupStatus.ACTIVE) {
            return;
        }
        var contexts = new HashMap<Long, TurnLockDO>();
        for (var row : locked) {
            if (row.getAgentId() != null && row.getContextKey() != null) {
                contexts.put(row.getAgentId(), row);
            }
        }
        boolean system = conv.getKind() == ConversationKind.SYSTEM;
        String notice = db.json
                .readTree(Objects.toString(message.getContent(), "{}"))
                .path("type")
                .asText();
        if (system
                ? !Set.of("friendRequestCreated", "adminWarning").contains(notice)
                : message.getKind() != MessageKind.USER) {
            return;
        }
        // A published runtime error starts no turn: two failing runtimes would otherwise answer each other forever.
        if (message.getTurnId() != null) {
            var source = data.turns().find(conversation, message.getTurnId());
            if (source != null && source.getState() == TurnState.FAILED) {
                return;
            }
        }
        long sender = message.getSenderId() == null ? 0 : message.getSenderId();
        var senderMember = members.stream()
                .filter(m -> m.getUserId() == sender)
                .findFirst()
                .orElse(null);
        if (!system && senderMember == null) {
            return;
        }
        var mentions = db.json.readTree(message.getMentions());
        var created = new ArrayList<AgentTurnDO>();
        for (var member : members) {
            long agent = member.getUserId();
            if (member.getUserType() == UserType.HUMAN) {
                continue;
            }
            var profile = profiles.get(agent);
            if (profile == null) {
                throw fail("UNAVAILABLE"); // Membership changed since the remote snapshot: retry.
            }
            if (profile.type() != UserType.AGENT || agent == sender) {
                continue;
            }
            boolean mentioned = false;
            for (var mention : mentions) {
                if (mention.asText().equals(Long.toString(agent))
                        || mention.asText().equals("all") && message.getSenderType() == UserType.HUMAN) {
                    mentioned = true;
                }
            }
            if (conv.getKind() == ConversationKind.GROUP && !mentioned) {
                continue;
            }
            var owner = profile.owner() == null
                    ? null
                    : profiles.get(id(profile.owner().id()));
            if (owner == null) {
                throw fail("UNAVAILABLE");
            }
            var turn = create(
                    conv,
                    message,
                    member,
                    senderMember,
                    profile,
                    owner.status() == AccountStatus.ACTIVE,
                    contexts.get(agent));
            if (turn != null) {
                created.add(turn);
            }
        }
        // Agents are woken first: telling the sender about the new states costs round trips the turn need not wait for.
        var listener = records.listener();
        for (var turn : created) {
            if (turn.getState() == TurnState.QUEUED) {
                afterCommit(() -> listener.available(turn.getAgentId(), conversation, routes.get(turn.getAgentId())));
            }
        }
        for (var turn : created) {
            afterCommit(() -> listener.created(turn));
        }
    }

    /** The new turn, or null when this delivery repeats one that already created it. */
    private AgentTurnDO create(
            ConversationDO conv,
            MessageDO message,
            ConversationMemberDO member,
            ConversationMemberDO senderMember,
            UserProfile profile,
            boolean ownerActive,
            TurnLockDO context) {
        long conversation = conv.getId();
        long agent = member.getUserId();
        long trigger = message.getId();
        long seq = message.getSeq();
        long epoch;
        long fromSeq;
        if (context != null) {
            epoch = context.getContextEpoch();
            fromSeq = context.getContextFromSeq();
        } else {
            // The Agent's first turn in this conversation creates its context.
            epoch = records.context(conversation, agent).getContextEpoch();
            fromSeq = records.version(conversation, agent, epoch).getFromSeq();
        }
        TurnState state = TurnState.QUEUED;
        String reason = null;
        if (seq < fromSeq) {
            state = TurnState.CANCELLED;
            reason = "contextReset";
        } else if (data.fences()
                        .countFenced(
                                conversation,
                                seq,
                                agent,
                                member.getMembershipId(),
                                senderMember == null ? null : senderMember.getUserId(),
                                senderMember == null ? null : senderMember.getMembershipId())
                > 0) {
            state = TurnState.CANCELLED;
            reason = "agentRemoved";
        } else if (profile.status() != AccountStatus.ACTIVE || !ownerActive) {
            state = TurnState.SKIPPED;
        }
        Instant now = clock.instant();
        var turn = new AgentTurnDO();
        turn.setConversationId(conversation);
        turn.setTurnId(db.ids.nextId());
        turn.setTriggerMessageId(trigger);
        turn.setTriggerSeq(seq);
        turn.setAgentId(agent);
        turn.setMembershipId(member.getMembershipId());
        turn.setContextEpoch(epoch);
        // A pre-reset trigger is a cancelled historical record, never executable in the new version.
        turn.setContextFromSeq(Math.min(seq, Math.max(fromSeq, member.getVisibleFromSeq())));
        turn.setContextToSeq(seq - 1);
        turn.setPromptVersion(TurnPrompts.VERSION);
        turn.setState(state);
        turn.setStateVersion(1);
        turn.setTriggerSentAt(message.getSentAt());
        turn.setCreatedAt(now);
        turn.setUpdatedAt(now);
        turn.setTriggerSenderId(message.getSenderId());
        turn.setTriggerSenderType(message.getSenderType());
        turn.setTriggerMembershipId(senderMember == null ? null : senderMember.getMembershipId());
        turn.setOwnerId(profile.owner() == null ? null : id(profile.owner().id()));
        turn.setCancelReason(reason);
        turn.setResolvedAt(state == TurnState.QUEUED ? null : now);
        turn.setRecoveryGeneration(records.generation);
        try {
            data.turns().insertTurn(turn);
        } catch (DuplicateKeyException repeated) {
            // A repeated delivery: the unique trigger key already holds this Agent's turn. The failed statement
            // alone is rolled back, so the other writes of the transaction still commit.
            return null;
        }
        if (seq >= fromSeq) {
            data.versions().raiseContextSeq(conversation, agent, epoch, seq);
        }
        return turn;
    }
}
