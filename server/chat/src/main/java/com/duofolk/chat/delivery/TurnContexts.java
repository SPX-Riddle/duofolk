package com.duofolk.chat.delivery;

import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.delivery.entity.AgentContextVersionDO;
import com.duofolk.chat.delivery.entity.TurnResetReceiptDO;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.model.UserType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.requestId;

/** Context resets: a new context epoch per Agent, recorded once per request. */
final class TurnContexts {
    private static final int RESETS_PER_MINUTE = 10;

    private final TurnRecords records;
    private final ConversationStore db;
    private final DeliveryMappers data;

    TurnContexts(TurnRecords records) {
        this.records = records;
        this.db = records.db;
        this.data = records.data;
    }

    Map<String, Object> reset(
            ChatActor actor, long conversation, String request, Map<Long, UserProfile> profiles, long seq) {
        actor.human();
        requestId(request);
        var conv = db.lock(conversation);
        db.member(conversation, actor.id());
        String previous = data.resets().selectResult(conversation, actor.id(), request);
        if (previous != null) {
            return readMap(previous);
        }
        db.writable(conv);
        var targets = new ArrayList<Long>();
        // Only possible Agents were read before the transaction (DeliveryBridge.prepare); known humans are skipped.
        var members = data.members().listMembers(conversation).stream()
                .sorted(Comparator.comparingLong(ConversationMemberDO::getUserId))
                .toList();
        for (var member : members) {
            if (member.getUserType() == UserType.HUMAN) {
                continue;
            }
            var p = profiles.get(member.getUserId());
            if (p == null) {
                throw fail("UNAVAILABLE");
            }
            if (p.type() == UserType.AGENT
                    && (conv.getKind() == ConversationKind.DIRECT
                            || p.owner() != null && p.owner().id().equals(Long.toString(actor.id())))) {
                targets.add(id(p.id()));
            }
        }
        if (targets.isEmpty()) {
            throw fail("FORBIDDEN");
        }
        // Per-actor, per-conversation rate bound; retries above never consume it again.
        if (data.resets()
                        .countSince(
                                conversation,
                                actor.id(),
                                records.clock.instant().minusSeconds(60))
                >= RESETS_PER_MINUTE) {
            throw fail("RATE_LIMITED");
        }
        var current = records.contexts(conversation, targets);
        long reset = db.ids.nextId();
        db.system(
                conversation,
                seq,
                "contextReset",
                map(
                        "actorId",
                        Long.toString(actor.id()),
                        "agentIds",
                        targets.stream().map(Object::toString).toList()));
        records.cancelAll(conversation, data.turns().listOpenByAgents(conversation, targets), "contextReset");
        data.versions().closeAll(conversation, current.values(), seq);
        var versions = new ArrayList<AgentContextVersionDO>();
        var contexts = new ArrayList<Map<String, Object>>();
        for (long agent : targets) {
            long epoch = current.get(agent).getContextEpoch();
            var next = new AgentContextVersionDO();
            next.setConversationId(conversation);
            next.setAgentId(agent);
            next.setContextEpoch(epoch + 1);
            next.setContextKey(UUID.randomUUID().toString());
            next.setFromSeq(seq + 1);
            next.setContextSeq(seq);
            next.setCreatedAt(records.clock.instant());
            versions.add(next);
            contexts.add(map(
                    "agentId", Long.toString(agent), "contextKey", next.getContextKey(), "contextEpoch", epoch + 1));
        }
        data.versions().insertVersions(versions);
        data.contexts().raiseEpochs(conversation, targets);
        var result = map(
                "resetId",
                Long.toString(reset),
                "resetSeq",
                Long.toString(seq),
                "agentIds",
                targets.stream().map(Object::toString).toList(),
                "contexts",
                contexts);
        var receipt = new TurnResetReceiptDO();
        receipt.setConversationId(conversation);
        receipt.setActorId(actor.id());
        receipt.setRequestId(request);
        receipt.setResult(db.json.writeValueAsString(result));
        receipt.setCreatedAt(records.clock.instant());
        data.resets().insertReceipt(receipt);
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String value) {
        return db.json.readValue(value, Map.class);
    }
}
