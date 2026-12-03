package com.duofolk.admin.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum AdminOperationState {
    PENDING("pending"),
    COMPLETED("completed"),
    FAILED("failed");

    @EnumValue
    private final String value;

    AdminOperationState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
