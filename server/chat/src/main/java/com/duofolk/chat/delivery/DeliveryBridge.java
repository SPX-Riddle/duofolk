package com.duofolk.chat.delivery;

import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.connection.ConnectionRoutes;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.chat.messaging.ChatAccounts;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.MessageService;
import com.duofolk.chat.messaging.TurnBridge;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.user.AccountRecords;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.redis.AccountRecord;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.duofolk.chat.delivery.DeliveryValues.outsideTransaction;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;

/** Coordinates independent owners. No network operation runs inside a conversation mutation. */
@Component
public class DeliveryBridge implements TurnBridge {
    private final JsonMapper json;
    private final DeliveryMappers tables;
    private final ConversationTurns turns;
    private final ChatAccounts accounts;
    private final AgentRuntimes runtimes;
    private final ConnectionPush push;
    private final ObjectProvider<DeliveryWorker> worker;

    public DeliveryBridge(
            JsonMapper json,
            DeliveryMappers tables,
            ConversationTurns turns,
            ChatAccounts accounts,
            AgentRuntimes runtimes,
            @Lazy ConnectionPush push,
            ObjectProvider<DeliveryWorker> worker) {
        this.json = json;
        this.tables = tables;
        this.turns = turns;
        this.accounts = accounts;
        this.runtimes = runtimes;
        this.push = push;
        this.worker = worker;
    }

    public Map<Long, UserProfile> prepare(long c) {
        outsideTransaction();
        // Only possible Agents and their owners matter to turns; members known to be human are skipped.
        return profiles(tables.members().listMembers(c).stream()
                .filter(m -> m.getUserType() != UserType.HUMAN)
                .map(ConversationMemberDO::getUserId)
                .toList());
    }

    /**
     * The Agent entry of each record carries the Agent's and its owner's status, so the user service is asked
     * only for an Agent whose entry is missing or fenced by a status change in progress.
     */
    @Override
    public AgentAccounts prepare(long c, List<ConversationMemberDO> visible, Map<Long, Map<String, String>> records) {
        outsideTransaction();
        var profiles = new LinkedHashMap<Long, UserProfile>();
        var routes = new HashMap<Long, List<ConnectionRoutes.Route>>();
        var unknown = new ArrayList<Long>();
        for (var member : visible) {
            if (member.getUserType() == UserType.HUMAN) {
                continue;
            }
            long agent = member.getUserId();
            var record = records.getOrDefault(agent, Map.of());
            var entry = AccountRecords.agentEntry(record.get(AccountRecord.AGENT));
            if (entry == null
                    || entry.status() == null
                    || entry.ownerStatus() == null
                    || !entry.id().equals(Long.toString(agent))
                    || !entry.ownerId().matches("[0-9]{1,19}")) {
                unknown.add(agent);
                continue;
            }
            profiles.put(
                    agent,
                    new UserProfile(
                            entry.id(),
                            UserType.AGENT,
                            null,
                            null,
                            null,
                            null,
                            new UserProfile.Owner(entry.ownerId(), null),
                            entry.status()));
            profiles.putIfAbsent(
                    id(entry.ownerId()),
                    new UserProfile(
                            entry.ownerId(), UserType.HUMAN, null, null, null, null, null, entry.ownerStatus()));
            var connections = new ArrayList<ConnectionRoutes.Route>();
            record.forEach((field, value) -> {
                if (field.startsWith(AccountRecord.ROUTE)) {
                    var route = json.readValue(value, ConnectionRoutes.Route.class);
                    if (route.channel() == ConnectionChannel.AGENT) {
                        connections.add(route);
                    }
                }
            });
            routes.put(agent, connections);
        }
        if (!unknown.isEmpty()) {
            profiles.putAll(profiles(unknown));
        }
        return new AgentAccounts(profiles, routes);
    }

    private Map<Long, UserProfile> profiles(List<Long> candidates) {
        if (candidates.isEmpty()) {
            return Map.of();
        }
        var profiles = new LinkedHashMap<>(accounts.profiles(candidates));
        var owners = profiles.values().stream()
                .filter(p -> p.owner() != null)
                .map(p -> id(p.owner().id()))
                .filter(owner -> !profiles.containsKey(owner))
                .distinct()
                .toList();
        if (!owners.isEmpty()) {
            profiles.putAll(accounts.profiles(owners));
        }
        return profiles;
    }

    public void fanout(long c, MessageDO m, List<ConversationMemberDO> members, Map<Long, UserProfile> profiles) {
        turns.fanout(c, m, members, profiles, Map.of());
    }

    @Override
    public void fanout(long c, MessageDO m, List<ConversationMemberDO> members, AgentAccounts prepared) {
        turns.fanout(c, m, members, prepared.profiles(), prepared.routes());
    }

    public void fanout(long c, MessageDO m, List<ConversationMemberDO> members) {
        throw new IllegalStateException("Prepare account snapshots before fanout");
    }

    public Map<String, Object> reset(ChatActor a, long c, String r, Map<Long, UserProfile> profiles, long seq) {
        return turns.reset(a, c, r, profiles, seq);
    }

    public Map<String, Object> reset(ChatActor a, long c, String r) {
        throw new IllegalStateException("Prepare account snapshots before reset");
    }

    public void cancelMessage(long c, long m, String r) {
        turns.cancelMessage(c, m, r);
    }

    public void cancelMember(long c, long u, long m, String r) {
        turns.cancelMember(c, u, m, r);
    }

    public void cancelConversation(long c, String r) {
        turns.cancelConversation(c, r);
    }

    public void cancelOwnedBy(long owner, String r) {
        outsideTransaction();
        turns.cancelOwnedBy(owner, r);
    }

    public Map<String, Object> cancel(ChatActor a, Map<String, Object> request) {
        return turns.cancel(a, request);
    }

    public List<Map<String, Object>> states(long c, long u, List<String> t, List<String> m) {
        return turns.states(c, u, t, m);
    }

    public boolean allowsAgentPush(long agent, Map<String, Object> frame) {
        boolean allowed = turns.allowsAgentPush(agent, frame);
        if (allowed && "cancelTurn".equals(frame.get("type"))) {
            var data = TurnResults.object(frame.get("data"));
            worker.getObject()
                    .stopping(
                            agent,
                            id(data.get("conversationId").toString()),
                            id(data.get("turnId").toString()));
        }
        return allowed;
    }

    public void validateUpload(long c, long a, long t, String purpose) {
        turns.validateUpload(c, a, t);
    }

    public void validateFullText(long c, long a, long t) {
        turns.validateUpload(c, a, t);
    }

    public String currentModel(long agent) {
        return runtimes.model(agent);
    }

    public void agentOpened(Hello hello) {
        outsideTransaction();
        worker.getObject().opened(hello.session().agentId(), hello.session().connectionId(), hello.activeTurns());
    }

    public void agentReady(Session session) {
        worker.getObject().ready(session.agentId(), session.connectionId());
    }

    public void agentDisconnected(Session session) {
        worker.getObject().disconnected(session.agentId(), session.connectionId());
    }

    public Map<String, Object> agentFrame(long agent, String connection, String type, Map<String, Object> data) {
        outsideTransaction();
        // Live events are high volume: no account or database work, only the replica's turn routes.
        if (type.equals("turnEvent")) {
            worker.getObject().event(agent, connection, data);
            return null;
        }
        if (type.equals("heartbeat")) {
            worker.getObject().heartbeat(agent, connection, refs(data.get("activeTurns")));
            return null;
        }
        // The connection checked the Agent's account record for this frame; turnResult rechecks its authority.
        switch (type) {
            case "ack" -> {
                if (!"chat".equals(TurnResults.string(data, "turnType"))) {
                    throw fail("INVALID_MESSAGE");
                }
                worker.getObject()
                        .acked(
                                agent,
                                connection,
                                id(TurnResults.string(data, "conversationId")),
                                id(TurnResults.string(data, "turnId")));
            }
            case "runtimeStatus" -> runtimes.update(agent, data);
            case "deliveryAvailable" ->
                worker.getObject()
                        .send(
                                agent,
                                connection,
                                data.containsKey("conversationId")
                                        ? Long.valueOf(
                                                id(data.get("conversationId").toString()))
                                        : null);
            case "turnResult" -> {
                if (!"chat".equals(TurnResults.string(data, "turnType"))) {
                    throw fail("INVALID_MESSAGE");
                }
                long c = id(TurnResults.string(data, "conversationId"));
                long t = id(TurnResults.string(data, "turnId"));
                var result = TurnResults.parse(data, json);
                // No account authority is asked (09 section 5.8 rule 4): this frame's check read the Agent's record
                // with its owner's status, and the turn's own lock reads the conversation's friendship.
                var profiles = result.outcome() == TurnState.REPLIED
                        ? mentioned(c, result.text())
                        : Map.<Long, UserProfile>of();
                // A reply's number is taken before the turn's transaction; a lost counter is raised once.
                boolean replies = result.outcome() == TurnState.REPLIED || result.outcome() == TurnState.FAILED;
                long seq = replies ? turns.replySeq(c) : 0;
                Map<String, Object> ack;
                try {
                    ack = turns.result(agent, c, t, result, profiles, seq);
                } catch (MessageService.SequenceTaken taken) {
                    turns.recoverSeq(c);
                    ack = turns.result(agent, c, t, result, profiles, turns.replySeq(c));
                } catch (ConversationTurns.TurnChanged changed) {
                    // A stop or a recall won; the rolled back reply left its number unused, and this time the turn
                    // only frees its slot.
                    ack = turns.result(agent, c, t, result, profiles, seq);
                }
                worker.getObject().finished(agent, c, t);
                return ack;
            }
            default -> throw fail("UNSUPPORTED_TYPE");
        }
        return null;
    }
    /** Parses a connector's activeTurns report; absent means none. */
    static List<TurnRef> refs(Object value) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list) || list.size() > 10000) {
            throw fail("INVALID_MESSAGE");
        }
        var result = new ArrayList<TurnRef>();
        for (Object item : list) {
            var ref = TurnResults.object(item);
            String type = TurnResults.string(ref, "turnType");
            if (!Set.of("chat", "event").contains(type)) {
                throw fail("INVALID_MESSAGE");
            }
            boolean hasConversation = ref.containsKey("conversationId");
            String conversation = hasConversation ? TurnResults.string(ref, "conversationId") : null;
            if ("chat".equals(type) && !hasConversation || "event".equals(type) && hasConversation) {
                throw fail("INVALID_MESSAGE");
            }
            result.add(new TurnRef(
                    type, conversation == null ? null : id(conversation), id(TurnResults.string(ref, "turnId"))));
        }
        return result;
    }

    /**
     * The display profiles of the members a group reply mentions, for the names its stored body shows: one read of
     * the members and one batch read of their profiles, and nothing for a reply that mentions no one.
     */
    private Map<Long, UserProfile> mentioned(long conversation, String text) {
        var ids = new LinkedHashSet<Long>();
        var matcher = TurnOutcomes.MENTION.matcher(text);
        while (matcher.find()) {
            ids.add(id(matcher.group(1)));
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        var members = tables.members().listMembers(conversation).stream()
                .map(ConversationMemberDO::getUserId)
                .filter(ids::contains)
                .toList();
        return members.isEmpty() ? Map.of() : accounts.displayProfiles(members);
    }
}
