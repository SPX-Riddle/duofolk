package com.duofolk.chat.user.model;

import com.baomidou.mybatisplus.annotation.EnumValue;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/** The WebSocket channel a connection ticket was issued for. */
public enum ConnectionChannel {
    WEB("web"),
    AGENT("agent");

    @EnumValue
    private final String value;

    ConnectionChannel(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    /** The wire value, so string concatenation never leaks the constant name. */
    @Override
    public String toString() {
        return value;
    }

    /** The constant for a wire or database value; {@code null} for an unknown value. */
    @JsonCreator
    public static ConnectionChannel from(String value) {
        for (ConnectionChannel item : values()) {
            if (item.value.equals(value)) {
                return item;
            }
        }
        return null;
    }
}
