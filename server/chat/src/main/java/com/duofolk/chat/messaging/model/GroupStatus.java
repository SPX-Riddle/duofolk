package com.duofolk.chat.messaging.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum GroupStatus {
    PREPARING("preparing"),
    ACTIVE("active"),
    DISSOLVED("dissolved");

    @EnumValue
    private final String value;

    GroupStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
