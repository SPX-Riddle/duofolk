package com.duofolk.user.agent.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum AgentStatus {
    ACTIVE("active"),
    BANNED("banned"),
    DEACTIVATED("deactivated");

    @EnumValue
    private final String value;

    AgentStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static AgentStatus from(String value) {
        for (AgentStatus status : values()) {
            if (status.value.equals(value)) {
                return status;
            }
        }
        return null;
    }
}
