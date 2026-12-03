package com.duofolk.user.account;

import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.agent.mapper.AgentMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.duofolk.user.account.AccountAccess.fail;

@Service
public class AccountAdministrationTransactions {
    private final UserMapper users;
    private final AgentMapper agents;

    public AccountAdministrationTransactions(UserMapper users, AgentMapper agents) {
        this.users = users;
        this.agents = agents;
    }

    @Transactional
    public void limit(long id, Integer limit) {
        if (users.lockHumanById(id) == null) {
            throw fail(ProtocolError.NOT_FOUND, "Human user not found");
        }
        users.updateAgentLimit(id, limit);
    }

    /** Agent administration locks the owner account before changing owner-visible state. */
    @Transactional
    public void changeAgentWithOwnerLock(long agentId, Runnable change) {
        Long ownerRow = agents.selectOwnerId(agentId);
        if (ownerRow == null) {
            throw fail(ProtocolError.NOT_FOUND, "Agent not found");
        }
        users.lockIds(List.of(ownerRow));
        change.run();
    }
}
