package com.duofolk.user.auth.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum AuthMutationState {
    PREPARED("prepared"),
    COMMITTED("committed"),
    COMPLETED("completed"),
    ABORTED("aborted"),
    SUPERSEDED("superseded");

    @EnumValue
    private final String value;

    AuthMutationState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static AuthMutationState from(String value) {
        for (AuthMutationState state : values()) {
            if (state.value.equals(value)) {
                return state;
            }
        }
        return null;
    }
}
