package com.duofolk.chat.attachment.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

/** State of one message's reference to a stored attachment object. */
public enum ReferenceState {
    AVAILABLE("available"),
    EXPIRED("expired"),
    RECALLED("recalled");

    @EnumValue
    private final String value;

    ReferenceState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
