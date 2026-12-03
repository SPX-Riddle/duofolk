package com.duofolk.admin.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum AuthMutationState {
    PREPARED("prepared"),
    COMMITTED("committed"),
    COMPLETED("completed"),
    ABORTED("aborted");

    @EnumValue
    private final String value;

    AuthMutationState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
