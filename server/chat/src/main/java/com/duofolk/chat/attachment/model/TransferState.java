package com.duofolk.chat.attachment.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum TransferState {
    UPLOADING("uploading"),
    BOUND("bound"),
    ORPHAN("orphan");

    @EnumValue
    private final String value;

    TransferState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static TransferState from(String value) {
        for (TransferState item : values()) {
            if (item.value.equals(value)) {
                return item;
            }
        }
        return null;
    }
}
