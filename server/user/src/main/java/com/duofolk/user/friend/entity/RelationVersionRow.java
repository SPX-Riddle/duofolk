package com.duofolk.user.friend.entity;

import com.duofolk.user.account.model.AccountStatus;

/** A user's status and its status and relationship versions, used by friendship checks and caches. */
public class RelationVersionRow {
    private Long id;
    private AccountStatus status;
    private long statusVersion;
    private long relationVersion;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public void setStatus(AccountStatus status) {
        this.status = status;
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
