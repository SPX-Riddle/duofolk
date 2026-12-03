package com.duofolk.user.agent.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum BanSource {
    OWNER("owner"),
    DIRECT("direct");

    @EnumValue
    private final String value;

    BanSource(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
