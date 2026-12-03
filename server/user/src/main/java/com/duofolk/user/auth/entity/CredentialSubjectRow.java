package com.duofolk.user.auth.entity;

import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.agent.model.AgentStatus;

/** The Agent and owner state behind an Agent credential. */
public class CredentialSubjectRow {
    private Long id;
    private Long ownerId;
    private AgentStatus status;
    private long statusVersion;
    private AccountStatus ownerStatus;
    private long ownerStatusVersion;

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

    public long getStatusVersion() {
        return statusVersion;
    }

    public void setStatusVersion(long statusVersion) {
        this.statusVersion = statusVersion;
    }

    public AccountStatus getOwnerStatus() {
        return ownerStatus;
    }

    public void setOwnerStatus(AccountStatus ownerStatus) {
        this.ownerStatus = ownerStatus;
    }

    public long getOwnerStatusVersion() {
        return ownerStatusVersion;
    }

    public void setOwnerStatusVersion(long ownerStatusVersion) {
        this.ownerStatusVersion = ownerStatusVersion;
    }
}
