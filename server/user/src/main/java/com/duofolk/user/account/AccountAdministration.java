package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.mapper.AccountAdminOperationMapper;
import com.duofolk.user.account.mapper.HumanAccountMapper;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.account.model.UserType;
import com.duofolk.user.agent.entity.AgentDO;
import com.duofolk.user.agent.mapper.AgentMapper;
import com.duofolk.user.agent.model.AgentStatus;
import com.duofolk.user.agent.model.BanSource;
import com.duofolk.user.auth.AuthenticationMutations;
import com.duofolk.user.auth.RandomCredentials;
import com.duofolk.user.events.UserEvents;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.duofolk.user.account.AccountAccess.fail;

@Service
public class AccountAdministration {
    private final UserMapper users;
    private final HumanAccountMapper humans;
    private final AgentMapper agents;
    private final AccountAdminOperationMapper receipts;
    private final AccountAdministrationTransactions transactions;
    private final AuthenticationMutations mutations;
    private final UserEvents events;

    public AccountAdministration(
            UserMapper users,
            HumanAccountMapper humans,
            AgentMapper agents,
            AccountAdminOperationMapper receipts,
            AccountAdministrationTransactions transactions,
            AuthenticationMutations mutations,
            UserEvents events) {
        this.users = users;
        this.humans = humans;
        this.agents = agents;
        this.receipts = receipts;
        this.transactions = transactions;
        this.mutations = mutations;
        this.events = events;
    }

    public void status(long id, String operationId, boolean banned, String reason) {
        String note = AccountAccess.text(reason, 500);
        String action = banned ? "ban" : "unban";
        if (banned && note.isBlank()) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "A ban reason is required");
        }
        if (operationId == null || !operationId.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid admin operation ID");
        }
        String digest = RandomCredentials.digest(id + ":" + action + ":" + note);
        if (replay(operationId, id, action, digest)) {
            return;
        }
        var user = users.selectById(id);
        if (user == null) {
            throw fail(ProtocolError.NOT_FOUND, "User not found");
        }
        var type = user.getType();
        Runnable change = () -> {
            if (replay(operationId, id, action, digest)) {
                return;
            }
            var state = users.lockStatus(id);
            if (state == AccountStatus.DEACTIVATED) {
                throw fail(ProtocolError.USER_DEACTIVATED, "Account is deactivated");
            }
            if (type == UserType.HUMAN) {
                var changes = new ArrayList<UserEvents.Change>();
                changeUser(id, banned, note, changes);
                changeOwnedAgents(id, banned, note, changes);
                if (!changes.isEmpty()) {
                    events.emit(changes);
                }
            } else {
                Long ownerRow = agents.selectOwnerId(id);
                if (ownerRow == null) {
                    throw fail(ProtocolError.NOT_FOUND, "Agent not found");
                }
                if (!banned) {
                    var owner = users.selectById(ownerRow);
                    if (owner == null || owner.getStatus() != AccountStatus.ACTIVE) {
                        throw fail(ProtocolError.ACCOUNT_BANNED, "Owner must be active before restoring Agent access");
                    }
                }
                changeAgent(id, banned, note, banned ? BanSource.DIRECT : null);
            }
            receipts.insertReceipt(operationId, id, action, digest);
            receipts.updateResult(
                    operationId,
                    JacksonDefaults.mapper()
                            .writeValueAsString(
                                    Map.of("userId", Long.toString(id), "status", banned ? "banned" : "active")));
        };
        // The business receipt is stable; each recoverable Redis attempt needs its own fenced mutation ID.
        if (type == UserType.HUMAN) {
            mutations.change(id, "admin-" + UUID.randomUUID(), null, ignored -> change.run());
        } else {
            transactions.changeAgentWithOwnerLock(id, change);
        }
    }

    private boolean replay(String operation, long id, String action, String digest) {
        var row = receipts.selectById(operation);
        if (row == null) {
            return false;
        }
        if (row.getSubjectId() != id || !action.equals(row.getAction()) || !digest.equals(row.getRequestDigest())) {
            throw fail(ProtocolError.IDEMPOTENCY_CONFLICT, "Admin operation content differs");
        }
        return true;
    }

    private void changeUser(long id, boolean banned, String reason, List<UserEvents.Change> changes) {
        var state = banned ? AccountStatus.BANNED : AccountStatus.ACTIVE;
        int changed = users.updateStatusConditional(id, state, banned, banned ? reason : null);
        if (changed > 0) {
            changes.add(new UserEvents.Change(
                    "UserStatusChanged",
                    "user",
                    id,
                    users.selectStatusVersion(id),
                    Map.of(
                            "userId",
                            Long.toString(id),
                            "status",
                            state.value(),
                            "reason",
                            banned ? reason : "",
                            "authorizationVersion",
                            humans.selectAuthVersionPlusOne(id))));
        }
    }

    /**
     * A ban reaches every active Agent of the owner and an unban every Agent the owner's ban reached, in three
     * statements whatever their number. The lock reads each Agent's version, so each event carries the next one.
     */
    private void changeOwnedAgents(long owner, boolean banned, String reason, List<UserEvents.Change> changes) {
        List<AgentDO> owned = banned ? agents.lockActiveByOwner(owner) : agents.lockBannedOwnerSourcedByOwner(owner);
        if (owned.isEmpty()) {
            return;
        }
        var ids = owned.stream().map(AgentDO::getId).toList();
        var state = banned ? AgentStatus.BANNED : AgentStatus.ACTIVE;
        agents.updateStatuses(ids, state, banned ? BanSource.OWNER : null);
        users.updateStatusForAgents(
                ids, banned ? AccountStatus.BANNED : AccountStatus.ACTIVE, banned, banned ? reason : null);
        for (var agent : owned) {
            changes.add(agentChange(agent.getId(), owner, agent.getStatusVersion() + 1, state, banned, reason));
        }
    }

    private void changeAgent(long id, boolean banned, String reason, BanSource source) {
        users.lockIds(List.of(id));
        var agent = agents.lockById(id);
        if (agent == null) {
            throw fail(ProtocolError.NOT_FOUND, "Agent not found");
        }
        var current = agent.getStatus();
        if (current == AgentStatus.DEACTIVATED) {
            return;
        }
        var state = banned ? AgentStatus.BANNED : AgentStatus.ACTIVE;
        if (current == state) {
            if (banned && source == BanSource.DIRECT) {
                agents.updateBanSource(id, BanSource.DIRECT);
            }
            return;
        }
        agents.updateStatus(id, state, source);
        long version = agents.selectStatusVersion(id);
        users.updateStatusForAgent(
                id, banned ? AccountStatus.BANNED : AccountStatus.ACTIVE, version, banned, banned ? reason : null);
        events.emit(List.of(agentChange(id, agent.getOwnerId(), version, state, banned, reason)));
    }

    private static UserEvents.Change agentChange(
            long id, long owner, long version, AgentStatus state, boolean banned, String reason) {
        return new UserEvents.Change(
                "AgentStatusChanged",
                "agent",
                id,
                version,
                Map.of(
                        "agentId",
                        Long.toString(id),
                        "ownerId",
                        Long.toString(owner),
                        "status",
                        state.value(),
                        "reason",
                        banned ? reason : ""));
    }

    public void limit(long id, Integer limit) {
        if (limit != null && (limit < -1 || limit > 100000)) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Agent limit must be -1 or 0..100000");
        }
        transactions.limit(id, limit);
    }
}
