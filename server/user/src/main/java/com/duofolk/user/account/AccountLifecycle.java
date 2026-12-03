package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.dto.LifecycleOperationView;
import com.duofolk.user.account.mapper.HumanAccountMapper;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.agent.mapper.AgentMapper;
import com.duofolk.user.agent.mapper.AgentOperationMapper;
import com.duofolk.user.agent.mapper.OnboardingCodeMapper;
import com.duofolk.user.agent.model.AgentStatus;
import com.duofolk.user.auth.AuthenticationMutations;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.friend.FriendDirectory;
import com.duofolk.user.friend.entity.FriendDO;
import com.duofolk.user.friend.mapper.FriendMapper;
import com.duofolk.user.friend.mapper.FriendRequestMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static com.duofolk.user.account.AccountAccess.fail;

@Service
public class AccountLifecycle {
    private static final int DEACTIVATION_ATTEMPTS = 3;
    private final UserMapper users;
    private final HumanAccountMapper humans;
    private final AgentMapper agents;
    private final AgentOperationMapper operations;
    private final OnboardingCodeMapper onboarding;
    private final FriendMapper friends;
    private final FriendRequestMapper friendRequests;
    private final AvatarFiles avatars;
    private final AccountLifecycleTransactions transactions;
    private final UserEvents events;
    private final AuthenticationMutations mutations;
    private final UserAccountRepository accounts;
    private final PasswordEncoder passwords;
    private FriendDirectory directory;

    public AccountLifecycle(
            UserMapper users,
            HumanAccountMapper humans,
            AgentMapper agents,
            AgentOperationMapper operations,
            OnboardingCodeMapper onboarding,
            FriendMapper friends,
            FriendRequestMapper friendRequests,
            AvatarFiles avatars,
            AccountLifecycleTransactions transactions,
            UserEvents events,
            AuthenticationMutations mutations,
            UserAccountRepository accounts,
            PasswordEncoder passwords) {
        this.users = users;
        this.humans = humans;
        this.agents = agents;
        this.operations = operations;
        this.onboarding = onboarding;
        this.friends = friends;
        this.friendRequests = friendRequests;
        this.avatars = avatars;
        this.transactions = transactions;
        this.events = events;
        this.mutations = mutations;
        this.accounts = accounts;
        this.passwords = passwords;
    }

    @Autowired(required = false)
    void setFriendDirectory(FriendDirectory directory) {
        this.directory = directory;
    }

    public LifecycleOperationView deactivateAgent(
            long agentId, Long requiredOwner, String operationId, Instant requested) {
        if (operationId == null || !operationId.matches("[A-Za-z0-9_-]{1,128}") || requested == null) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid deactivation request");
        }
        // The owner is read before the transaction so its first statement is the owner lock; an Agent
        // never changes owners.
        Long owner = agents.selectOwnerId(agentId);
        if (owner == null) {
            throw fail(ProtocolError.NOT_FOUND, "Agent not found");
        }
        return transactions.deactivateAgent(agentId, requiredOwner, operationId, requested, owner);
    }

    public LifecycleOperationView query(long owner, long agent, String operation) {
        var row = operations.findByOwnerAndAgent(operation, owner, agent);
        if (row == null) {
            throw fail(ProtocolError.NOT_FOUND, "Operation not found");
        }
        return new LifecycleOperationView(
                row.getOperationId(),
                Long.toString(row.getAgentId()),
                row.getStatus().value(),
                row.getStatusVersion());
    }

    /**
     * Deactivation also writes the user rows of every friend and Agent, so the commit locks them with the account's
     * row, in ID order, as its first statement. They are read before it without locks; when a friendship was added
     * in between, the change rolls back and starts over.
     */
    public void deactivateHuman(long id, String password) {
        var verified =
                accounts.findById(id).orElseThrow(() -> new ApiException(ErrorCode.AUTH_REQUIRED, "Account not found"));
        if (password == null || !passwords.matches(password, verified.passwordHash())) {
            throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Incorrect password");
        }
        for (int attempt = 1; ; attempt++) {
            var peers = new TreeSet<Long>();
            friends.listRowsOf(id).forEach(row -> peers.add(peer(row, id)));
            peers.addAll(agents.listIdsByOwner(id));
            try {
                mutations.change(
                        id, UUID.randomUUID().toString(), null, peers, current -> deactivate(verified, current, peers));
                return;
            } catch (PeersChanged changed) {
                if (attempt == DEACTIVATION_ATTEMPTS) {
                    throw new ApiException(ErrorCode.UNAVAILABLE, "Friends changed during deactivation; retry");
                }
            }
        }
    }

    private void deactivate(UserAccount verified, UserAccount current, Set<Long> locked) {
        long id = current.id();
        if (!Objects.equals(verified.passwordHash(), current.passwordHash())
                || current.status() != AccountStatus.ACTIVE) {
            throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Account credentials changed");
        }
        var owned = agents.lockByOwner(id);
        var rows = friends.listRowsOf(id);
        var peers = new TreeSet<Long>();
        rows.forEach(row -> peers.add(peer(row, id)));
        if (!locked.containsAll(peers) || owned.stream().anyMatch(agent -> !locked.contains(agent.getId()))) {
            throw new PeersChanged();
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var deactivated = owned.stream()
                .filter(agent -> agent.getStatus() != AgentStatus.DEACTIVATED)
                .map(agent -> new AccountLifecycleTransactions.Agent(
                        agent.getId(), id, agent.getStatus(), agent.getStatusVersion(), current.status()))
                .toList();
        var changes = new ArrayList<UserEvents.Change>(transactions.deactivateAll(
                deactivated,
                deactivated.stream().map(agent -> UUID.randomUUID().toString()).toList(),
                now));
        if (!peers.isEmpty()) {
            var raised = List.copyOf(peers);
            users.incrementRelationVersion(raised);
            if (directory != null) {
                // The peers' cached directories still list a deactivated user until they are fenced.
                directory.statusChanged(raised);
            }
            friends.deleteRows(rows);
        }
        friendRequests.deletePendingFrom(id);
        friendRequests.deletePendingTo(id);
        String avatar = users.selectAvatarKey(id);
        users.deactivateHuman(id);
        humans.deactivate(id);
        onboarding.revokeByOwner(id);
        avatars.deleteAfterCommit(avatar);
        changes.add(new UserEvents.Change(
                "UserDeactivated",
                "user",
                id,
                current.statusVersion() + 1,
                Map.of("userId", Long.toString(id), "authorizationVersion", current.authVersion() + 1)));
        events.emit(changes);
    }

    private static long peer(FriendDO row, long id) {
        return row.getUserId() == id ? row.getFriendId() : row.getUserId();
    }

    /** A friend or an Agent appeared between the unlocked read and the locks. */
    private static final class PeersChanged extends RuntimeException {
        PeersChanged() {
            super(null, null, false, false);
        }
    }
}
