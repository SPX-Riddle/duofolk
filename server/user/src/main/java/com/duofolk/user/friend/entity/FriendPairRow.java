package com.duofolk.user.friend.entity;

import java.time.Instant;

/**
 * What a new friend request depends on, read in one statement after both users are locked: the friendship in each
 * direction, both friend counts, a recent rejection, and the pair's pending request with its effective expiry.
 */
public class FriendPairRow {
    private boolean fromHasTo;
    private boolean toHasFrom;
    private long fromFriends;
    private long toFriends;
    private boolean rejectedRecently;
    private Long pendingId;
    private long pendingFromId;
    private long pendingToId;
    private String pendingMessage;
    private String pendingRemark;
    private Instant pendingCreatedAt;
    private boolean pendingExpired;

    public boolean isFromHasTo() {
        return fromHasTo;
    }

    public void setFromHasTo(boolean fromHasTo) {
        this.fromHasTo = fromHasTo;
    }

    public boolean isToHasFrom() {
        return toHasFrom;
    }

    public void setToHasFrom(boolean toHasFrom) {
        this.toHasFrom = toHasFrom;
    }

    public long getFromFriends() {
        return fromFriends;
    }

    public void setFromFriends(long fromFriends) {
        this.fromFriends = fromFriends;
    }

    public long getToFriends() {
        return toFriends;
    }

    public void setToFriends(long toFriends) {
        this.toFriends = toFriends;
    }

    public boolean isRejectedRecently() {
        return rejectedRecently;
    }

    public void setRejectedRecently(boolean rejectedRecently) {
        this.rejectedRecently = rejectedRecently;
    }

    public Long getPendingId() {
        return pendingId;
    }

    public void setPendingId(Long pendingId) {
        this.pendingId = pendingId;
    }

    public long getPendingFromId() {
        return pendingFromId;
    }

    public void setPendingFromId(long pendingFromId) {
        this.pendingFromId = pendingFromId;
    }

    public long getPendingToId() {
        return pendingToId;
    }

    public void setPendingToId(long pendingToId) {
        this.pendingToId = pendingToId;
    }

    public String getPendingMessage() {
        return pendingMessage;
    }

    public void setPendingMessage(String pendingMessage) {
        this.pendingMessage = pendingMessage;
    }

    public String getPendingRemark() {
        return pendingRemark;
    }

    public void setPendingRemark(String pendingRemark) {
        this.pendingRemark = pendingRemark;
    }

    public Instant getPendingCreatedAt() {
        return pendingCreatedAt;
    }

    public void setPendingCreatedAt(Instant pendingCreatedAt) {
        this.pendingCreatedAt = pendingCreatedAt;
    }

    public boolean isPendingExpired() {
        return pendingExpired;
    }

    public void setPendingExpired(boolean pendingExpired) {
        this.pendingExpired = pendingExpired;
    }
}
