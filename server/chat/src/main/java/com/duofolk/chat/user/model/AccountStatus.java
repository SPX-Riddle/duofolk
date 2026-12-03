package com.duofolk.chat.user.model;

import com.baomidou.mybatisplus.annotation.EnumValue;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/** Account status as the user service reports it and the lifecycle tables store it. */
public enum AccountStatus {
    ACTIVE("active"),
    BANNED("banned"),
    DEACTIVATED("deactivated");

    @EnumValue
    private final String value;

    AccountStatus(String value) {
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
    public static AccountStatus from(String value) {
        for (AccountStatus item : values()) {
            if (item.value.equals(value)) {
                return item;
            }
        }
        return null;
    }
}
