package com.duofolk.chat.messaging.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum WarningState {
    PENDING("pending"),
    COMPLETED("completed");

    @EnumValue
    private final String value;

    WarningState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
