package com.duofolk.chat.delivery.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("agent_context_version")
public class AgentContextVersionDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("agent_id")
    private long agentId;

    @TableField("context_epoch")
    private long contextEpoch;

    @TableField("context_key")
    private String contextKey;

    @TableField("from_seq")
    private long fromSeq;

    @TableField("to_seq")
    private Long toSeq;

    @TableField("context_seq")
    private long contextSeq;

    @TableField("created_at")
    private Instant createdAt;

    public long getConversationId() {
        return conversationId;
    }

    public void setConversationId(long conversationId) {
        this.conversationId = conversationId;
    }

    public long getAgentId() {
        return agentId;
    }

    public void setAgentId(long agentId) {
        this.agentId = agentId;
    }

    public long getContextEpoch() {
        return contextEpoch;
    }

    public void setContextEpoch(long contextEpoch) {
        this.contextEpoch = contextEpoch;
    }

    public String getContextKey() {
        return contextKey;
    }

    public void setContextKey(String contextKey) {
        this.contextKey = contextKey;
    }

    public long getFromSeq() {
        return fromSeq;
    }

    public void setFromSeq(long fromSeq) {
        this.fromSeq = fromSeq;
    }

    public Long getToSeq() {
        return toSeq;
    }

    public void setToSeq(Long toSeq) {
        this.toSeq = toSeq;
    }

    public long getContextSeq() {
        return contextSeq;
    }

    public void setContextSeq(long contextSeq) {
        this.contextSeq = contextSeq;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
