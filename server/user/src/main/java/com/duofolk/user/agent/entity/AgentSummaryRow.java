package com.duofolk.user.agent.entity;

import com.duofolk.user.agent.model.AgentStatus;

/** The Agent summary returned to internal callers, with the versions its cache is fenced by. */
public class AgentSummaryRow {
    private Long id;
    private Long ownerId;
    private AgentStatus status;
    private String runtimeKind;
    private String nickname;
    private long statusVersion;
    private long profileVersion;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public AgentStatus getStatus() {
        return status;
    }

    public void setStatus(AgentStatus status) {
        this.status = status;
    }

    public String getRuntimeKind() {
        return runtimeKind;
    }

    public void setRuntimeKind(String runtimeKind) {
        this.runtimeKind = runtimeKind;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public long getStatusVersion() {
        return statusVersion;
    }

    public void setStatusVersion(long statusVersion) {
        this.statusVersion = statusVersion;
    }

    public long getProfileVersion() {
        return profileVersion;
    }

    public void setProfileVersion(long profileVersion) {
        this.profileVersion = profileVersion;
    }
}
