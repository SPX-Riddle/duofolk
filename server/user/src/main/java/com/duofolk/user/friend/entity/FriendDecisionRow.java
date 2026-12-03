package com.duofolk.user.friend.entity;

/** A locked request with its effective status and what the friend limit check needs about both users. */
public class FriendDecisionRow extends FriendRequestDO {
    private long fromFriends;
    private long toFriends;
    private boolean fromHasTo;
    private boolean toHasFrom;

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
}
