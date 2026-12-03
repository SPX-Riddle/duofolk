package com.duofolk.user.agent;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.user.account.VersionedCache;
import com.duofolk.user.agent.mapper.AgentMapper;
import com.duofolk.user.api.AgentSummary;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Agent summaries cached by the Agent's status version and its user row's profile version. Every
 * change that alters either fences the entry inside its transaction, so a fill that read the
 * database earlier cannot revive an older summary.
 */
@Service
public class AgentDirectory {
    private static final Duration TTL = Duration.ofMinutes(10);
    private static final int BATCH = 500;
    private final AgentMapper agents;
    private final VersionedCache cache;
    private final JsonMapper json = JacksonDefaults.mapper();

    public AgentDirectory(AgentMapper agents, VersionedCache cache) {
        this.agents = agents;
        this.cache = cache;
    }

    /** The summaries of the Agents among these IDs; a missing Agent is omitted. */
    public List<AgentSummary> batch(List<String> ids) {
        if (ids == null || ids.size() > 500) {
            throw new IllegalArgumentException("At most 500 Agent IDs are allowed");
        }
        var numbers = ids.stream().map(AgentDirectory::id).distinct().toList();
        if (numbers.isEmpty()) {
            return List.of();
        }
        var cached = cache.getAll(numbers.stream().map(AgentDirectory::key).toList());
        var summaries = new LinkedHashMap<Long, AgentSummary>();
        var missing = new ArrayList<Long>();
        for (long id : numbers) {
            var data = cached.get(key(id));
            if (data == null) {
                missing.add(id);
            } else {
                summaries.put(id, json.convertValue(data, AgentSummary.class));
            }
        }
        for (int offset = 0; offset < missing.size(); offset += BATCH) {
            fill(missing.subList(offset, Math.min(missing.size(), offset + BATCH)), summaries);
        }
        return numbers.stream()
                .filter(summaries::containsKey)
                .map(summaries::get)
                .toList();
    }

    private void fill(List<Long> ids, Map<Long, AgentSummary> summaries) {
        var fills = new ArrayList<VersionedCache.Entry>();
        for (var row : agents.summaries(ids)) {
            var summary = new AgentSummary(
                    Long.toString(row.getId()),
                    Long.toString(row.getOwnerId()),
                    row.getStatus().value(),
                    row.getRuntimeKind(),
                    row.getNickname());
            summaries.put(row.getId(), summary);
            fills.add(VersionedCache.Entry.of(
                    key(row.getId()),
                    row.getStatusVersion(),
                    row.getProfileVersion(),
                    json.convertValue(summary, Map.class)));
        }
        cache.fillAll(fills, TTL);
    }

    /**
     * The markers of the summaries of the Agents among these IDs, read in one statement; written inside the
     * transaction that changed the Agents or their user rows. A human's ID has no summary.
     */
    public List<VersionedCache.Fence> fences(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return agents.summaryVersions(List.copyOf(ids)).stream()
                .map(row ->
                        VersionedCache.Fence.of(key(row.getId()), row.getStatusVersion(), row.getProfileVersion(), TTL))
                .toList();
    }

    static long id(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]{0,18}")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Invalid Agent ID");
        }
    }

    static String key(long agentId) {
        return "user:agent-summary:{" + agentId + "}";
    }
}
