package com.duofolk.user.friend.entity;

/** One friend list entry. */
public class FriendPeerRow {
    private Long friendId;
    private String remark;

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
