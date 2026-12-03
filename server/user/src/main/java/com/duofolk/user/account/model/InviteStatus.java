package com.duofolk.user.account.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum InviteStatus {
    UNUSED("unused"),
    USED("used"),
    REVOKED("revoked");

    @EnumValue
    private final String value;

    InviteStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static InviteStatus from(String value) {
        for (InviteStatus status : values()) {
            if (status.value.equals(value)) {
                return status;
            }
        }
        return null;
    }
}
