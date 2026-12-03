package com.duofolk.chat.messaging.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/** How forwarded messages appear: one message copied as is, or several merged into one record. */
public enum ForwardMode {
    INDIVIDUAL("individual"),
    MERGED("merged");

    private final String value;

    ForwardMode(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @Override
    public String toString() {
        return value;
    }

    /** The constant for a wire value; {@code null} for an unknown value. */
    @JsonCreator
    public static ForwardMode from(String value) {
        for (ForwardMode mode : values()) {
            if (mode.value.equals(value)) {
                return mode;
            }
        }
        return null;
    }
}
