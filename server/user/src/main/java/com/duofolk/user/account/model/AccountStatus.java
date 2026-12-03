package com.duofolk.user.account.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum AccountStatus {
    ACTIVE("active"),
    BANNED("banned"),
    DEACTIVATED("deactivated");

    @EnumValue
    private final String value;

    AccountStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static AccountStatus from(String value) {
        for (AccountStatus status : values()) {
            if (status.value.equals(value)) {
                return status;
            }
        }
        return null;
    }
}
