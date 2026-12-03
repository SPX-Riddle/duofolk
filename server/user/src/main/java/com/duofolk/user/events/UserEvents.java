package com.duofolk.user.events;

import com.duofolk.common.mq.EventEnvelope;
import com.duofolk.common.mq.ReliableTasks;
import com.duofolk.user.account.AccountProfileCache;
import com.duofolk.user.account.VersionedCache;
import com.duofolk.user.account.entity.UserProfileRow;
import com.duofolk.user.account.model.UserType;
import com.duofolk.user.agent.AgentDirectory;
import com.duofolk.user.auth.AgentCredentialCache;
import com.duofolk.user.friend.FriendDirectory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class UserEvents {
    /** The key of the account event topic under {@code duofolk.rocketmq.topics}. */
    public static final String TOPIC_KEY = "account-events";
    /** Every change that alters what {@code /me} returns or an owner's status emits one of these. */
    private static final Set<String> PROFILE_CHANGES = Set.of("ProfileUpdated", "UserDeactivated", "UserStatusChanged");

    private static final Set<String> STATUS_CHANGES = Set.of("UserDeactivated", "UserStatusChanged");

    /** One account event; {@code version} is the aggregate version after the change. */
    public record Change(String type, String aggregate, long id, long version, Object data) {}

    private final ReliableTasks tasks;
    private final long generation;
    private final String topic;
    private AccountProfileCache profiles;
    private AgentCredentialCache agents;
    private FriendDirectory friends;
    private AgentDirectory agentSummaries;
    private VersionedCache cache;
    private ObjectProvider<AccountEventPublisher> publisher;

    public UserEvents(
            ReliableTasks tasks,
            @Value("${duofolk.recovery-generation}") long generation,
            @Value("${duofolk.rocketmq.topics." + TOPIC_KEY + "}") String topic) {
        this.topic = topic;
        if (generation < 0) {
            throw new IllegalArgumentException("Recovery generation must be nonnegative");
        }
        this.generation = generation;
        this.tasks = tasks;
    }

    @Autowired(required = false)
    void setProfileCache(AccountProfileCache profiles) {
        this.profiles = profiles;
    }

    @Autowired(required = false)
    void setAgentCredentialCache(AgentCredentialCache agents) {
        this.agents = agents;
    }

    @Autowired(required = false)
    void setFriendDirectory(FriendDirectory friends) {
        this.friends = friends;
    }

    @Autowired(required = false)
    void setAgentDirectory(AgentDirectory agentSummaries) {
        this.agentSummaries = agentSummaries;
    }

    /** Writes the markers of all caches; they share one Valkey. */
    @Autowired(required = false)
    void setVersionedCache(VersionedCache cache) {
        this.cache = cache;
    }

    /** Resolved when an event commits; the publisher itself depends on this class. */
    @Autowired(required = false)
    void setPublisher(ObjectProvider<AccountEventPublisher> publisher) {
        this.publisher = publisher;
    }

    /**
     * Emits inside the changing transaction, after the versions were raised. Cache fences are written
     * here too, so a change whose fence cannot be written fails instead of leaving stale entries.
     */
    public String emit(String type, String aggregate, long id, long version, Object data) {
        return emit(List.of(new Change(type, aggregate, id, version, data))).getFirst();
    }

    /**
     * Like {@link #emit(String, String, long, long, Object)} for several changes: two statements for the outbox, at
     * most one statement per kind of cache for the versions, and one Valkey round trip for every marker.
     */
    public List<String> emit(List<Change> changes) {
        var ids = append(changes);
        fence(changes);
        publishAfterCommit();
        return ids;
    }

    /**
     * {@code ProfileUpdated} for a profile row read after the change under the row lock: the event version and the
     * profile markers come from the row, and only an Agent, which has a summary, needs its summary versions read.
     */
    public void profileUpdated(UserProfileRow row) {
        long id = row.getId();
        append(List.of(new Change(
                "ProfileUpdated", "user", id, row.getProfileVersion(), Map.of("userId", Long.toString(id)))));
        fenceProfile(row);
        publishAfterCommit();
    }

    /**
     * The cache markers of a profile change that no other service is told of, such as a new avatar: the
     * row carries the versions after the change; only an Agent, which has a summary, needs its summary versions read.
     */
    public void fenceProfile(UserProfileRow row) {
        long id = row.getId();
        var fences = new ArrayList<VersionedCache.Fence>();
        if (profiles != null) {
            fences.addAll(profiles.fences(row));
        }
        if (agentSummaries != null && row.getType() == UserType.AGENT) {
            fences.addAll(agentSummaries.fences(List.of(id)));
        }
        write(fences);
    }

    private List<String> append(List<Change> changes) {
        var envelopes = changes.stream()
                .map(c -> new EventEnvelope<>(
                        UUID.randomUUID().toString(),
                        c.type(),
                        1,
                        c.aggregate(),
                        Long.toString(c.id()),
                        Long.toString(c.version()),
                        Instant.now(),
                        c.data()))
                .toList();
        tasks.appendEnumerated(topic, envelopes, "account-event", List.of("chat"), generation);
        return envelopes.stream().map(EventEnvelope::eventId).toList();
    }

    private void fence(List<Change> changes) {
        var profileChanges = new LinkedHashSet<Long>();
        var summaryChanges = new LinkedHashSet<Long>();
        var agentChanges = new LinkedHashSet<Long>();
        var statusChanges = new LinkedHashSet<Long>();
        for (var change : changes) {
            boolean user = "user".equals(change.aggregate());
            if (user && PROFILE_CHANGES.contains(change.type())) {
                profileChanges.add(change.id());
                // A profile change of an Agent also changes what its summary shows; a human has none.
                summaryChanges.add(change.id());
            }
            if ("agent".equals(change.aggregate()) && "AgentStatusChanged".equals(change.type())) {
                agentChanges.add(change.id());
                summaryChanges.add(change.id());
            }
            if (user && STATUS_CHANGES.contains(change.type())) {
                statusChanges.add(change.id());
            }
        }
        var fences = new ArrayList<VersionedCache.Fence>();
        if (profiles != null) {
            fences.addAll(profiles.fences(profileChanges));
        }
        if (agentSummaries != null) {
            fences.addAll(agentSummaries.fences(summaryChanges));
        }
        if (agents != null) {
            // An owner's status change also changes what its Agents' credentials authenticate.
            fences.addAll(agents.fences(agentChanges, statusChanges));
        }
        if (friends != null) {
            fences.addAll(friends.statusFences(statusChanges));
        }
        write(fences);
    }

    private void write(List<VersionedCache.Fence> fences) {
        if (!fences.isEmpty()) {
            if (cache == null) {
                throw new IllegalStateException("Cache markers need the versioned cache");
            }
            cache.fenceAll(fences);
        }
    }

    /** chat learns of the event on commit instead of the next publisher tick, which still covers a failure. */
    private void publishAfterCommit() {
        if (publisher == null || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                var target = publisher.getIfAvailable();
                if (target != null) {
                    target.publishSoon();
                }
            }
        });
    }

    public ReliableTasks tasks() {
        return tasks;
    }
}
