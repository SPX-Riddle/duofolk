package com.duofolk.chat.messaging.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum MessageStatus {
    NORMAL("normal"),
    RECALLED("recalled");

    @EnumValue
    private final String value;

    MessageStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static MessageStatus from(String value) {
        for (MessageStatus status : values()) {
            if (status.value.equals(value)) {
                return status;
            }
        }
        return null;
    }
}
