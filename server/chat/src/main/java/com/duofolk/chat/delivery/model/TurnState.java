package com.duofolk.chat.delivery.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

/** Turn lifecycle. Every state except queued and processing is terminal. */
public enum TurnState {
    QUEUED("queued"),
    PROCESSING("processing"),
    REPLIED("replied"),
    NO_REPLY("noReply"),
    FAILED("failed"),
    CANCELLED("cancelled"),
    UNDELIVERED("undelivered"),
    SKIPPED("skipped");

    @EnumValue
    private final String value;

    TurnState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public boolean terminal() {
        return this != QUEUED && this != PROCESSING;
    }

    public static TurnState from(String value) {
        for (TurnState item : values()) {
            if (item.value.equals(value)) {
                return item;
            }
        }
        return null;
    }
}
