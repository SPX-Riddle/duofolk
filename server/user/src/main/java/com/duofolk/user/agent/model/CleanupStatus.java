package com.duofolk.user.agent.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum CleanupStatus {
    NONE("none"),
    PENDING("pending"),
    COMPLETED("completed");

    @EnumValue
    private final String value;

    CleanupStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static CleanupStatus from(String value) {
        for (CleanupStatus status : values()) {
            if (status.value.equals(value)) {
                return status;
            }
        }
        return null;
    }
}
