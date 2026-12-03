package com.duofolk.chat.conversation.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum ConversationKind {
    DIRECT("direct"),
    SYSTEM("system"),
    GROUP("group");

    @EnumValue
    private final String value;

    ConversationKind(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static ConversationKind from(String value) {
        for (ConversationKind kind : values()) {
            if (kind.value.equals(value)) {
                return kind;
            }
        }
        return null;
    }
}
