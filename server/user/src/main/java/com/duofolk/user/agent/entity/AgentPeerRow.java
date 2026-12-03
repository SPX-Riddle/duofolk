package com.duofolk.user.agent.entity;

import com.duofolk.user.agent.model.AgentStatus;

/** One of an owner's Agents, locked, with the versions its friend cache is fenced at. */
public class AgentPeerRow {
    private long id;
    private AgentStatus agentStatus;
    private long statusVersion;
    private long relationVersion;

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public AgentStatus getAgentStatus() {
        return agentStatus;
    }

    public void setAgentStatus(AgentStatus agentStatus) {
        this.agentStatus = agentStatus;
    }

    public long getStatusVersion() {
        return statusVersion;
    }

    public void setStatusVersion(long statusVersion) {
        this.statusVersion = statusVersion;
    }

    public long getRelationVersion() {
        return relationVersion;
    }

    public void setRelationVersion(long relationVersion) {
        this.relationVersion = relationVersion;
    }
}
