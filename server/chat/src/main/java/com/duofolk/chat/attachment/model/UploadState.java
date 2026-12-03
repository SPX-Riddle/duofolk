package com.duofolk.chat.attachment.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum UploadState {
    PENDING("pending"),
    UPLOADING("uploading"),
    VERIFIED("verified"),
    FAILED("failed");

    @EnumValue
    private final String value;

    UploadState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static UploadState from(String value) {
        for (UploadState item : values()) {
            if (item.value.equals(value)) {
                return item;
            }
        }
        return null;
    }
}
