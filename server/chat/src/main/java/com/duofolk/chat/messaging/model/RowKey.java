package com.duofolk.chat.messaging.model;

import java.util.Objects;

/** A row of a conversation-scoped table, such as a message or a turn, by its conversation and its ID. */
public final class RowKey {
    private long conversationId;
    private long id;

    public RowKey() {}

    public RowKey(long conversationId, long id) {
        this.conversationId = conversationId;
        this.id = id;
    }

    public long getConversationId() {
        return conversationId;
    }

    public void setConversationId(long conversationId) {
        this.conversationId = conversationId;
    }

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RowKey key && key.conversationId == conversationId && key.id == id;
    }

    @Override
    public int hashCode() {
        return Objects.hash(conversationId, id);
    }

    @Override
    public String toString() {
        return conversationId + "/" + id;
    }
}
