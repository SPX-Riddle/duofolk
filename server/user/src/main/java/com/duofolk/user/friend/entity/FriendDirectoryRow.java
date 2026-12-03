package com.duofolk.user.friend.entity;

import com.duofolk.user.account.model.AccountStatus;

/** One friend row of a user, with the versions that fence the user's cached directory. */
public class FriendDirectoryRow {
    private Long id;
    private AccountStatus status;
    private long statusVersion;
    private long relationVersion;
    private Long friendId;
    private String remark;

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

    /** Null for a user without friends; the user's row still comes back. */
    public Long getFriendId() {
        return friendId;
    }

    public void setFriendId(Long friendId) {
        this.friendId = friendId;
    }

    public String getRemark() {
        return remark;
    }

    public void setRemark(String remark) {
        this.remark = remark;
    }
}
