package com.duofolk.user.account.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum UserType {
    HUMAN("human"),
    AGENT("agent");

    @EnumValue
    private final String value;

    UserType(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static UserType from(String value) {
        for (UserType type : values()) {
            if (type.value.equals(value)) {
                return type;
            }
        }
        return null;
    }
}
