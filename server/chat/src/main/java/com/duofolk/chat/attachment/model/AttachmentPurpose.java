package com.duofolk.chat.attachment.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum AttachmentPurpose {
    NORMAL("normal"),
    REPLY_FULL_TEXT("replyFullText");

    @EnumValue
    private final String value;

    AttachmentPurpose(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static AttachmentPurpose from(String value) {
        for (AttachmentPurpose item : values()) {
            if (item.value.equals(value)) {
                return item;
            }
        }
        return null;
    }
}
