package com.duofolk.user.agent.entity;

import com.duofolk.user.agent.model.AgentStatus;
import com.duofolk.user.agent.model.CleanupStatus;

/** An Agent as exposed to its owner, with credential validity resolved in the query. */
public class AgentViewRow {
    private Long id;
    private String nickname;
    private String runtimeKind;
    private AgentStatus status;
    private boolean credentialValid;
    private CleanupStatus cleanupStatus;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public String getRuntimeKind() {
        return runtimeKind;
    }

    public void setRuntimeKind(String runtimeKind) {
        this.runtimeKind = runtimeKind;
    }

    public AgentStatus getStatus() {
        return status;
    }

    public void setStatus(AgentStatus status) {
        this.status = status;
    }

    public boolean isCredentialValid() {
        return credentialValid;
    }

    public void setCredentialValid(boolean credentialValid) {
        this.credentialValid = credentialValid;
    }

    public CleanupStatus getCleanupStatus() {
        return cleanupStatus;
    }

    public void setCleanupStatus(CleanupStatus cleanupStatus) {
        this.cleanupStatus = cleanupStatus;
    }
}
