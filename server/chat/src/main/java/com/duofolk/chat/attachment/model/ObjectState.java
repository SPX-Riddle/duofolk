package com.duofolk.chat.attachment.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum ObjectState {
    AVAILABLE("available"),
    DELETING("deleting");

    @EnumValue
    private final String value;

    ObjectState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static ObjectState from(String value) {
        for (ObjectState item : values()) {
            if (item.value.equals(value)) {
                return item;
            }
        }
        return null;
    }
}
