package com.duofolk.user.account;

import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.dto.LifecycleOperationView;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.agent.entity.AgentOperationDO;
import com.duofolk.user.agent.mapper.AgentMapper;
import com.duofolk.user.agent.mapper.AgentOperationMapper;
import com.duofolk.user.agent.mapper.OnboardingCodeMapper;
import com.duofolk.user.agent.model.AgentStatus;
import com.duofolk.user.events.UserEvents;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.duofolk.user.account.AccountAccess.fail;

@Service
public class AccountLifecycleTransactions {
    private final UserMapper users;
    private final AgentMapper agents;
    private final AgentOperationMapper operations;
    private final OnboardingCodeMapper onboarding;
    private final UserEvents events;

    public AccountLifecycleTransactions(
            UserMapper users,
            AgentMapper agents,
            AgentOperationMapper operations,
            OnboardingCodeMapper onboarding,
            UserEvents events) {
        this.users = users;
        this.agents = agents;
        this.operations = operations;
        this.onboarding = onboarding;
        this.events = events;
    }

    /**
     * The caller reads the Agent's owner before the transaction; an Agent never changes owners. The
     * first statement here is the owner lock, so a retry that waited for the owner sees the receipt
     * committed by the request it waited for.
     */
    @Transactional
    public LifecycleOperationView deactivateAgent(
            long agentId, Long requiredOwner, String operationId, Instant requested, long owner) {
        var agent = lockAgent(agentId, owner, requiredOwner);
        var prior = operation(operationId);
        if (prior.isPresent()) {
            var receipt = prior.get();
            if (!receipt.agentId().equals(Long.toString(agentId))
                    || !requested.equals(operations.selectRequestCreatedAt(operationId))) {
                throw fail(ProtocolError.IDEMPOTENCY_CONFLICT, "Operation content differs");
            }
            return receipt;
        }
        Instant now = Instant.now();
        if (requested.isBefore(now.minusSeconds(86400)) || requested.isAfter(now.plusSeconds(300))) {
            throw fail(ProtocolError.REQUEST_EXPIRED, "Request is outside its verification window");
        }
        if (agent.ownerStatus() != AccountStatus.ACTIVE) {
            throw fail(ProtocolError.USER_DEACTIVATED, "Owner is not active");
        }
        if (agent.status() != AgentStatus.ACTIVE) {
            throw fail(
                    agent.status() == AgentStatus.BANNED
                            ? ProtocolError.ACCOUNT_BANNED
                            : ProtocolError.USER_DEACTIVATED,
                    "Agent is not active");
        }
        return deactivate(agent, operationId, requested, true);
    }

    /** Locks the owner row first, as every caller identifies that owner before its transaction. */
    Agent lockAgent(long id, long owner, Long expectedOwner) {
        if (expectedOwner != null && owner != expectedOwner) {
            throw fail(ProtocolError.NOT_AGENT_OWNER, "Agent belongs to another owner");
        }
        var ownerStatus = users.lockStatus(owner);
        users.lockIds(List.of(id));
        var agent = agents.lockById(id);
        if (agent == null || agent.getOwnerId() != owner) {
            throw fail(ProtocolError.NOT_FOUND, "Agent not found");
        }
        return new Agent(id, owner, agent.getStatus(), agent.getStatusVersion(), ownerStatus);
    }

    private LifecycleOperationView deactivate(Agent agent, String operationId, Instant requested, boolean revokeCodes) {
        var changes = deactivateAll(List.of(agent), List.of(operationId), requested);
        if (revokeCodes) {
            onboarding.revokeByAgent(agent.id());
        }
        events.emit(changes);
        return new LifecycleOperationView(operationId, Long.toString(agent.id()), "pending", agent.version() + 1);
    }

    /**
     * Deactivates locked Agents in three statements whatever their number and returns their events for the caller to
     * emit with its own. Deactivating the owner revokes all of its onboarding codes with one indexed statement; the
     * Agents' own codes always carry their owner.
     */
    List<UserEvents.Change> deactivateAll(List<Agent> deactivated, List<String> operationIds, Instant requested) {
        if (deactivated.isEmpty()) {
            return List.of();
        }
        var rows = new ArrayList<AgentMapper.Deactivation>();
        var records = new ArrayList<AgentOperationDO>();
        var changes = new ArrayList<UserEvents.Change>();
        for (int i = 0; i < deactivated.size(); i++) {
            var agent = deactivated.get(i);
            String operationId = operationIds.get(i);
            long version = agent.version() + 1;
            rows.add(new AgentMapper.Deactivation(agent.id(), version, operationId));
            var operation = new AgentOperationDO();
            operation.setOperationId(operationId);
            operation.setAgentId(agent.id());
            operation.setOwnerId(agent.owner());
            operation.setRequestCreatedAt(requested);
            operation.setStatusVersion(version);
            records.add(operation);
            changes.add(new UserEvents.Change(
                    "AgentStatusChanged",
                    "agent",
                    agent.id(),
                    version,
                    Map.of(
                            "agentId",
                            Long.toString(agent.id()),
                            "ownerId",
                            Long.toString(agent.owner()),
                            "status",
                            "deactivated",
                            "operationId",
                            operationId)));
        }
        agents.deactivateAll(rows);
        users.deactivateAgentUsers(
                rows.stream().map(AgentMapper.Deactivation::id).toList());
        operations.insertOperations(records);
        return changes;
    }

    private Optional<LifecycleOperationView> operation(String id) {
        return Optional.ofNullable(operations.findByOperationId(id))
                .map(row -> new LifecycleOperationView(
                        row.getOperationId(),
                        Long.toString(row.getAgentId()),
                        row.getStatus().value(),
                        row.getStatusVersion()));
    }

    record Agent(long id, long owner, AgentStatus status, long version, AccountStatus ownerStatus) {}
}
