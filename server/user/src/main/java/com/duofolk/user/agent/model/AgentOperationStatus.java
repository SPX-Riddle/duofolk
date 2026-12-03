package com.duofolk.user.agent.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum AgentOperationStatus {
    PENDING("pending"),
    COMPLETED("completed");

    @EnumValue
    private final String value;

    AgentOperationStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static AgentOperationStatus from(String value) {
        for (AgentOperationStatus status : values()) {
            if (status.value.equals(value)) {
                return status;
            }
        }
        return null;
    }
}
