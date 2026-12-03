package com.duofolk.user.auth;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.AccountRecord;
import com.duofolk.user.account.VersionedCache;
import com.duofolk.user.agent.mapper.AgentCredentialMapper;
import com.duofolk.user.auth.entity.CredentialSubjectRow;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Agent token authentication, kept in the Agent's {@link AccountRecord} and versioned by the Agent's
 * and the owner's status versions. Tokens never change for an Agent, so only status changes fence the
 * entry, inside the transaction that makes them. Chat reads the same entry on every frame.
 */
@Component
public class AgentCredentialCache {
    private static final Duration TTL = Duration.ofDays(1);
    private final VersionedCache cache;
    private final AgentCredentialMapper credentials;
    private final JsonMapper json = JacksonDefaults.mapper();

    public AgentCredentialCache(VersionedCache cache, AgentCredentialMapper credentials) {
        this.cache = cache;
        this.credentials = credentials;
    }

    /** The Agent and owner state for this Agent's token digest, or null for any other token. */
    public CredentialSubjectRow authenticate(String agentId, String digest) {
        return authenticate(agentId, digest, null, Instant.now());
    }

    /**
     * Reads the cached entry and, when {@code rate} is given, counts this request in the same script.
     * Returns null when the database must answer (no entry, a marker, another token); an inactive
     * entry is returned without counting, so the caller reports the account state instead of a limit.
     */
    public CredentialSubjectRow authenticate(String agentId, String digest, AuthRateLimits.Slot rate, Instant now) {
        if (rate == null) {
            var cached = cache.get(AccountRecord.key(agentId), AccountRecord.AGENT);
            return cached != null && digest.equals(cached.get("digest"))
                    ? json.convertValue(cached, CredentialSubjectRow.class)
                    : load(agentId, digest);
        }
        // Both keys carry the Agent's ID as their hash tag, so the script stays in one Cluster slot.
        List<String> result = cache.scripted()
                .evalList(
                        """
                local current = redis.call('HGET', KEYS[1], ARGV[1])
                if not current then return {} end
                local entry = cjson.decode(current)
                if entry.data == nil or entry.data.digest ~= ARGV[2] then return {'mismatch'} end
                if entry.data.status ~= 'active' or entry.data.ownerStatus ~= 'active' then
                  return {current, '0'}
                end
                local count = redis.call('INCR', KEYS[2])
                if count == 1 then redis.call('PEXPIRE', KEYS[2], ARGV[3]) end
                return {current, tostring(count)}
                """,
                        List.of(AccountRecord.key(agentId), rate.key(now)),
                        AccountRecord.AGENT,
                        digest,
                        Long.toString(Math.max(1, rate.remainingMillis(now))));
        if (result.isEmpty() || "mismatch".equals(result.getFirst())) {
            return load(agentId, digest);
        }
        var data = json.readValue(result.getFirst(), CachedAgent.class).data();
        long count = Long.parseLong(result.get(1));
        if (data == null) {
            return load(agentId, digest);
        }
        if (count > 0) {
            rate.enforce(count, now);
        }
        return data;
    }

    private CredentialSubjectRow load(String agentId, String digest) {
        var subject = credentials.authenticate(digest);
        if (subject == null || !Objects.equals(Long.toString(subject.getId()), agentId)) {
            return null;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> data = new HashMap<>(json.convertValue(subject, Map.class));
        data.put("digest", digest);
        cache.fill(
                AccountRecord.key(agentId),
                AccountRecord.AGENT,
                subject.getStatusVersion(),
                subject.getOwnerStatusVersion(),
                data,
                TTL);
        return subject;
    }

    /**
     * The markers of the credentials of these Agents and of every Agent of these owners, read in one statement;
     * written inside the transaction that changed their statuses.
     */
    public List<VersionedCache.Fence> fences(Collection<Long> agentIds, Collection<Long> ownerIds) {
        if (agentIds.isEmpty() && ownerIds.isEmpty()) {
            return List.of();
        }
        return credentials.cacheVersions(List.copyOf(agentIds), List.copyOf(ownerIds)).stream()
                .map(row -> VersionedCache.Fence.of(
                        AccountRecord.key(Long.toString(row.getAgentId())),
                        AccountRecord.AGENT,
                        row.getStatusVersion(),
                        row.getOwnerStatusVersion(),
                        TTL))
                .toList();
    }

    /** The stored entry: its versions and the subject. */
    private record CachedAgent(long a, long b, CredentialSubjectRow data) {}
}
