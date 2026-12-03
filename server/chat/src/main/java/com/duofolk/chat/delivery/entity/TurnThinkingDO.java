package com.duofolk.chat.delivery.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("turn_thinking")
public class TurnThinkingDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("turn_id")
    private long turnId;

    @TableField("text")
    private String text;

    @TableField("truncated")
    private boolean truncated;

    @TableField("original_bytes")
    private long originalBytes;

    @TableField("created_at")
    private Instant createdAt;

    public long getConversationId() {
        return conversationId;
    }

    public void setConversationId(long conversationId) {
        this.conversationId = conversationId;
    }

    public long getTurnId() {
        return turnId;
    }

    public void setTurnId(long turnId) {
        this.turnId = turnId;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public boolean isTruncated() {
        return truncated;
    }

    public void setTruncated(boolean truncated) {
        this.truncated = truncated;
    }

    public long getOriginalBytes() {
        return originalBytes;
    }

    public void setOriginalBytes(long originalBytes) {
        this.originalBytes = originalBytes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
