package com.duofolk.chat.conversation.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum MemberRole {
    MEMBER("member"),
    OWNER("owner");

    @EnumValue
    private final String value;

    MemberRole(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static MemberRole from(String value) {
        for (MemberRole role : values()) {
            if (role.value.equals(value)) {
                return role;
            }
        }
        return null;
    }
}
