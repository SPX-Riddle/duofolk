package com.duofolk.user.agent;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.Product;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.RegistrationRules;
import com.duofolk.user.account.UserIdGenerator;
import com.duofolk.user.account.entity.UserDO;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.account.model.UserType;
import com.duofolk.user.agent.dto.AgentIdentity;
import com.duofolk.user.agent.dto.AgentView;
import com.duofolk.user.agent.dto.OnboardRequest;
import com.duofolk.user.agent.dto.OnboardingResult;
import com.duofolk.user.agent.dto.OwnerView;
import com.duofolk.user.agent.entity.AgentDO;
import com.duofolk.user.agent.entity.AgentPeerRow;
import com.duofolk.user.agent.entity.AgentViewRow;
import com.duofolk.user.agent.mapper.AgentCredentialMapper;
import com.duofolk.user.agent.mapper.AgentMapper;
import com.duofolk.user.agent.mapper.OnboardingCodeMapper;
import com.duofolk.user.agent.model.AgentStatus;
import com.duofolk.user.agent.model.CleanupStatus;
import com.duofolk.user.auth.RandomCredentials;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.friend.FriendDirectory;
import com.duofolk.user.friend.mapper.FriendMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

@Service
public class AgentTransactions {
    private final UserMapper users;
    private final AgentMapper agents;
    private final AgentCredentialMapper credentials;
    private final OnboardingCodeMapper onboarding;
    private final FriendMapper friends;
    private final UserIdGenerator userIds;
    private final UserEvents events;
    private final int defaultAgentLimit;
    private FriendDirectory directory;

    public AgentTransactions(
            UserMapper users,
            AgentMapper agents,
            AgentCredentialMapper credentials,
            OnboardingCodeMapper onboarding,
            FriendMapper friends,
            UserIdGenerator userIds,
            UserEvents events,
            @Value("${duofolk.default-agent-limit}") int defaultAgentLimit) {
        if (defaultAgentLimit < -1 || defaultAgentLimit > 100000) {
            throw new IllegalArgumentException("DEFAULT_AGENT_LIMIT must be -1 or 0..100000");
        }
        this.users = users;
        this.agents = agents;
        this.credentials = credentials;
        this.onboarding = onboarding;
        this.friends = friends;
        this.userIds = userIds;
        this.events = events;
        this.defaultAgentLimit = defaultAgentLimit;
    }

    /** The friend cache a new Agent's friendships are fenced in; absent only in tests without Valkey. */
    @Autowired(required = false)
    void setFriendDirectory(FriendDirectory directory) {
        this.directory = directory;
    }

    @Transactional
    public void issueCode(long ownerId, String operationId, String digest, Instant expires) {
        Owner owner = lockOwner(ownerId);
        checkLimit(owner);
        onboarding.revokeUnusedByOwner(ownerId);
        onboarding.insertIssue(ownerId, operationId, digest, expires);
    }

    @Transactional
    public void reconnect(long ownerId, long agentId, String operationId, String digest, Instant expires) {
        Owner owner = lockOwner(ownerId);
        checkLimit(owner);
        var agent = agents.lockOwnedById(agentId, ownerId);
        if (agent == null) {
            throw failure(ProtocolError.NOT_AGENT_OWNER, "Agent does not belong to this owner");
        }
        if (agent.getStatus() != AgentStatus.DEACTIVATED) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Only deactivated Agents can reconnect");
        }
        if (agent.getCleanupStatus() != CleanupStatus.COMPLETED) {
            throw failure(ProtocolError.AGENT_CLEANUP_PENDING, "Agent cleanup is not complete");
        }
        onboarding.revokeUnusedByOwner(ownerId);
        onboarding.revokeByAgent(agentId);
        onboarding.insertReconnect(ownerId, agentId, operationId, digest, expires);
    }

    /**
     * The caller resolves the code's owner before the transaction; a code never changes owners. The
     * first statement here is the owner lock, so a replay that waited sees the winner's committed use.
     */
    @Transactional
    public OnboardingResult redeem(OnboardRequest request, String digest, long ownerId) {
        // All codes share the owner lock, so distinct codes cannot concurrently exceed the limit.
        Owner owner = lockOwner(ownerId);
        var code = onboarding.lockByDigest(digest);
        if (code == null || code.getOwnerId() == null || code.getOwnerId() != ownerId) {
            throw failure(ProtocolError.INVITE_CODE_INVALID, "Invalid onboarding code");
        }
        Instant now = Instant.now();
        if (code.isRevoked()) {
            throw failure(ProtocolError.ONBOARDING_CODE_USED, "Onboarding operation was revoked");
        }
        if (code.getUsedAt() != null) {
            if (!Objects.equals(code.getInstallId(), request.installId())) {
                throw failure(ProtocolError.ONBOARDING_CODE_USED, "Code belongs to a different installation");
            }
            if (!code.getUsedAt().plusSeconds(86400).isAfter(now)) {
                throw failure(ProtocolError.ONBOARDING_CODE_EXPIRED, "Onboarding replay window expired");
            }
            AgentView agent = agent(code.getAgentId());
            if (AgentStatus.from(agent.status()) != AgentStatus.ACTIVE) {
                throw failure(ProtocolError.ONBOARDING_CODE_USED, "Onboarding operation is no longer valid");
            }
            if (!Objects.equals(agent.runtime(), request.runtime())) {
                throw failure(
                        ProtocolError.ONBOARDING_CODE_USED,
                        "Onboarding code already created a "
                                + agent.runtime()
                                + " Agent; request a new code for "
                                + request.runtime());
            }
            return result(agent, owner, code.getOperationId(), true);
        }
        if (!code.getExpiresAt().isAfter(now)) {
            throw failure(ProtocolError.ONBOARDING_CODE_EXPIRED, "Onboarding code expired");
        }
        // The Agents' user rows are locked after the owner's; they count toward the limit and become friends.
        var peers = agents.lockPeersOfOwner(owner.id());
        checkLimit(
                owner,
                peers.stream()
                        .filter(peer -> peer.getAgentStatus() != AgentStatus.DEACTIVATED)
                        .count());
        if (code.getTargetAgentId() != null) {
            long id = code.getTargetAgentId();
            var agent = agents.lockById(id);
            if (agent == null || agent.getOwnerId() != owner.id() || agent.getStatus() != AgentStatus.DEACTIVATED) {
                throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Agent cannot be restored");
            }
            if (agent.getCleanupStatus() != CleanupStatus.COMPLETED) {
                throw failure(ProtocolError.AGENT_CLEANUP_PENDING, "Agent cleanup is not complete");
            }
            long version = agent.getStatusVersion() + 1;
            agents.restore(id, version, request.runtime());
            users.activateAgentUser(id, version);
            markUsed(digest, request, id);
            events.emit(
                    "AgentStatusChanged",
                    "agent",
                    id,
                    version,
                    Map.of("agentId", Long.toString(id), "ownerId", Long.toString(owner.id()), "status", "active"));
            return result(agent(id), owner, code.getOperationId(), false);
        }
        long id = userIds.next();
        String nickname = request.name() == null
                ? OnboardingRules.defaultName(owner.nickname(), request.runtime(), owner.language())
                : RegistrationRules.normalizeNickname(request.name());
        var user = new UserDO();
        user.setId(id);
        user.setType(UserType.AGENT);
        user.setStatus(AccountStatus.ACTIVE);
        user.setNickname(nickname);
        user.setLanguage(owner.language());
        users.insertAgentUser(user);
        var agent = new AgentDO();
        agent.setId(id);
        agent.setOwnerId(owner.id());
        agent.setRuntimeKind(request.runtime());
        agents.insertAgent(agent);
        // The Agent ID prefix lets authentication read the Agent's record directly; the random part is the secret.
        String token = RandomCredentials.create(Product.AGENT_TOKEN_PREFIX + id + "_");
        credentials.insertCredential(id, token.getBytes(StandardCharsets.UTF_8), RandomCredentials.digest(token));
        markUsed(digest, request, id);
        befriend(id, owner, peers);
        var view = new AgentView(
                Long.toString(id),
                nickname,
                request.runtime(),
                AgentStatus.ACTIVE.value(),
                true,
                CleanupStatus.NONE.value());
        return result(view, owner, code.getOperationId(), false, token);
    }

    /**
     * The new Agent becomes a friend of its owner and of every other Agent of the owner: one insert, one version
     * raise and one outbox write for all of them, and the friend cache fenced in one round trip. Every user row
     * involved is locked, so each version is the one before this change.
     */
    private void befriend(long id, Owner owner, List<AgentPeerRow> agentsOfOwner) {
        // A new user's versions start at 1; the owner's come from its lock.
        var versions = new TreeMap<Long, long[]>();
        versions.put(owner.id(), new long[] {owner.statusVersion(), owner.relationVersion()});
        for (var peer : agentsOfOwner) {
            if (peer.getId() != id) {
                versions.put(peer.getId(), new long[] {peer.getStatusVersion(), peer.getRelationVersion()});
            }
        }
        var peers = List.copyOf(versions.keySet());
        friends.insertAutomatic(id, peers);
        var raised = new ArrayList<>(peers);
        raised.add(id);
        users.incrementRelationVersion(raised);
        long agentVersion = 2;
        var changes = new ArrayList<UserEvents.Change>();
        changes.add(new UserEvents.Change(
                "AgentCreated",
                "agent",
                id,
                1,
                Map.of("agentId", Long.toString(id), "ownerId", Long.toString(owner.id()))));
        var edges = new ArrayList<FriendDirectory.Edge>();
        versions.forEach((peer, version) -> {
            long peerVersion = version[1] + 1;
            changes.add(new UserEvents.Change(
                    "FriendAdded",
                    "user",
                    peer,
                    peerVersion,
                    Map.of(
                            "userId",
                            Long.toString(peer),
                            "friendId",
                            Long.toString(id),
                            "userVersion",
                            peerVersion,
                            "friendVersion",
                            agentVersion)));
            edges.add(new FriendDirectory.Edge(peer, id, version[0], peerVersion));
            edges.add(new FriendDirectory.Edge(id, peer, 1, agentVersion));
        });
        events.emit(changes);
        if (directory != null) {
            directory.edgesChanged(edges);
        }
    }

    private void markUsed(String digest, OnboardRequest request, long id) {
        onboarding.markUsed(
                digest,
                id,
                request.installId(),
                request.connector().version(),
                request.connector().os(),
                request.connector().arch());
    }

    private AgentView agent(long id) {
        var row = agents.viewById(id);
        if (row == null) {
            throw failure(ProtocolError.NOT_FOUND, "Agent not found");
        }
        return view(row);
    }

    private static AgentView view(AgentViewRow row) {
        return new AgentView(
                Long.toString(row.getId()),
                row.getNickname(),
                row.getRuntimeKind(),
                row.getStatus().value(),
                row.isCredentialValid(),
                row.getCleanupStatus().value());
    }

    private OnboardingResult result(AgentView agent, Owner owner, String operationId, boolean replayed) {
        return result(agent, owner, operationId, replayed, credentials.selectPlaintext(Long.parseLong(agent.id())));
    }

    private OnboardingResult result(AgentView agent, Owner owner, String operationId, boolean replayed, String token) {
        if (token == null) {
            throw new ApiException(ErrorCode.UNAVAILABLE, "Agent credential is unavailable");
        }
        return new OnboardingResult(
                new AgentIdentity(agent.id(), agent.nickname()),
                new OwnerView(Long.toString(owner.id()), owner.nickname()),
                token,
                replayed,
                operationId);
    }

    private Owner lockOwner(long id) {
        var row = users.lockHumanById(id);
        if (row == null) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Owner is not available");
        }
        var owner = new Owner(
                row.getId(),
                row.getNickname(),
                row.getLanguage(),
                row.getStatus(),
                row.getAgentLimit(),
                row.getStatusVersion(),
                row.getRelationVersion());
        if (owner.status() != AccountStatus.ACTIVE) {
            throw failure(
                    owner.status() == AccountStatus.BANNED
                            ? ProtocolError.ACCOUNT_BANNED
                            : ProtocolError.USER_DEACTIVATED,
                    "Owner is not active");
        }
        return owner;
    }

    private void checkLimit(Owner owner) {
        if (limit(owner) >= 0) {
            checkLimit(owner, agents.countActiveByOwner(owner.id()));
        }
    }

    private void checkLimit(Owner owner, long active) {
        int limit = limit(owner);
        if (limit >= 0 && active >= limit) {
            throw failure(ProtocolError.AGENT_LIMIT_REACHED, "Agent limit reached");
        }
    }

    /** A per-owner value set by an administrator overrides the instance default; -1 means unlimited. */
    private int limit(Owner owner) {
        return owner.limit() == null ? defaultAgentLimit : owner.limit();
    }

    private static ApiException failure(ProtocolError code, String message) {
        return new ApiException(ErrorCode.fromCode(code.code), message);
    }

    record Owner(
            long id,
            String nickname,
            String language,
            AccountStatus status,
            Integer limit,
            long statusVersion,
            long relationVersion) {}
}
