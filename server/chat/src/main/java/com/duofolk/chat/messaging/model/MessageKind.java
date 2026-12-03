package com.duofolk.chat.messaging.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum MessageKind {
    USER("user"),
    SYSTEM("system");

    @EnumValue
    private final String value;

    MessageKind(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static MessageKind from(String value) {
        for (MessageKind kind : values()) {
            if (kind.value.equals(value)) {
                return kind;
            }
        }
        return null;
    }
}
