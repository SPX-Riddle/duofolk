package com.duofolk.chat.events.model;

import com.baomidou.mybatisplus.annotation.EnumValue;

/** What became of a received account event. */
public enum AccountEventState {
    /** Applied in the transaction that wrote the row. */
    COMPLETED("COMPLETED"),
    /** A status change whose conversations are worked through in batches (chat_lifecycle_operation). */
    LIFECYCLE("LIFECYCLE"),
    /** A type this version has no handler for, kept so that a later version can apply it. */
    DEFERRED("DEFERRED");

    @EnumValue
    private final String value;

    AccountEventState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
