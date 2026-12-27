package com.duofolk.chat.delivery;

import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.delivery.mapper.AgentLastOnlineMapper;
import com.duofolk.chat.messaging.ChatAccounts;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ChatValues;
import com.duofolk.chat.user.model.UserType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.text;

/** Runtime details are owner-only display data, never an admission or liveness authority. */
@Component
public class AgentRuntimes {
    public interface Store {
        void put(long agent, Map<String, Object> status);

        Map<String, Object> get(long agent);

        /** The statuses of these Agents that have one, read together. */
        Map<Long, Map<String, Object>> getAll(Collection<Long> agents);
    }

    private final Store store;
    private final ChatAccounts accounts;
    private final ConnectionPush push;
    /** Absent when last-online times are not tracked; queries then report none. */
    private final AgentLastOnlineMapper lastOnline;

    public AgentRuntimes(Store store, ChatAccounts accounts, ConnectionPush push) {
        this(store, accounts, push, null);
    }

    @Autowired
    public AgentRuntimes(
            Store store, ChatAccounts accounts, @Lazy ConnectionPush push, AgentLastOnlineMapper lastOnline) {
        this.store = store;
        this.accounts = accounts;
        this.push = push;
        this.lastOnline = lastOnline;
    }

    public void update(long agent, Map<String, Object> data) {
        if (data.containsKey("kind")) {
            throw fail("INVALID_MESSAGE");
        }
        TurnResults.string(data, "runtimeId");
        TurnResults.string(data, "version");
        if (!Set.of("full", "restricted").contains(TurnResults.string(data, "runMode"))
                || !Set.of("ready", "notInstalled", "notLoggedIn", "error")
                        .contains(TurnResults.string(data, "state"))) {
            throw fail("INVALID_MESSAGE");
        }
        if (data.containsKey("model")) {
            text(TurnResults.string(data, "model"), 0, 255);
        }
        if (data.get("detail") != null) {
            TurnResults.string(data, "detail");
        }
        var status = new LinkedHashMap<String, Object>();
        for (String key : List.of("runtimeId", "version", "model", "runMode", "state", "detail")) {
            if (data.containsKey(key)) {
                status.put(key, data.get(key));
            }
        }
        store.put(agent, status);
    }

    /**
     * The owner's Agents among {@code ids}: one profile read, then their connections, statuses and last online times
     * each read together, however many there are.
     */
    public List<Map<String, Object>> query(ChatActor actor, List<String> ids) {
        actor.human();
        accounts.active(actor.id());
        if (ids == null || ids.isEmpty() || ids.size() > 500 || new HashSet<>(ids).size() != ids.size()) {
            throw fail("INVALID_ARGUMENT");
        }
        var profiles = accounts.profiles(ids.stream().map(ChatValues::id).toList());
        var owned = new ArrayList<Long>();
        for (String value : ids) {
            var p = profiles.get(id(value));
            if (p != null
                    && p.type() == UserType.AGENT
                    && p.owner() != null
                    && p.owner().id().equals(Long.toString(actor.id()))) {
                owned.add(id(value));
            }
        }
        if (owned.isEmpty()) {
            return List.of();
        }
        var online = push.online(owned);
        var statuses = store.getAll(owned);
        var last = new HashMap<Long, Instant>();
        if (lastOnline != null) {
            lastOnline.selectAll(owned).forEach(row -> last.put(row.getAgentId(), row.getObservedAt()));
        }
        var result = new ArrayList<Map<String, Object>>();
        for (long agent : owned) {
            result.add(map(
                    "agentId",
                    Long.toString(agent),
                    "online",
                    online.contains(agent),
                    "runtimeStatus",
                    httpStatus(statuses.get(agent)),
                    "lastOnlineAt",
                    last.get(agent)));
        }
        return result;
    }

    public String model(long agent) {
        var status = store.get(agent);
        return status == null ? null : (String) status.get("model");
    }

    static Map<String, Object> httpStatus(Map<String, Object> status) {
        if (status == null) {
            return null;
        }
        var result = new LinkedHashMap<>(status);
        if (!result.containsKey("kind") && result.containsKey("runtimeId")) {
            result.put("kind", result.remove("runtimeId"));
        }
        return result;
    }
}
