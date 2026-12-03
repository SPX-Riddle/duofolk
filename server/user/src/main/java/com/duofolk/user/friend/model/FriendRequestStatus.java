package com.duofolk.user.friend.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum FriendRequestStatus {
    PENDING("pending"),
    ACCEPTED("accepted"),
    REJECTED("rejected"),
    WITHDRAWN("withdrawn"),
    EXPIRED("expired");

    @EnumValue
    private final String value;

    FriendRequestStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static FriendRequestStatus from(String value) {
        for (FriendRequestStatus status : values()) {
            if (status.value.equals(value)) {
                return status;
            }
        }
        return null;
    }
}
