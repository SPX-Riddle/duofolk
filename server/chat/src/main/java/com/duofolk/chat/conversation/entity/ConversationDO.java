package com.duofolk.chat.conversation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.conversation.model.ConversationKind;

import java.time.Instant;

@TableName("conversation")
public class ConversationDO {
    @TableId(type = IdType.INPUT)
    private Long id;

    @TableField("kind")
    private ConversationKind kind;

    @TableField("first_user_id")
    private Long firstUserId;

    @TableField("second_user_id")
    private Long secondUserId;

    @TableField("relationship_active")
    private boolean relationshipActive;

    @TableField("first_relation_version")
    private long firstRelationVersion;

    @TableField("second_relation_version")
    private long secondRelationVersion;

    @TableField("last_seq")
    private long lastSeq;

    @TableField("expired_before_seq")
    private long expiredBeforeSeq;

    @TableField("last_mention_all_seq")
    private long lastMentionAllSeq;

    @TableField("created_at")
    private Instant createdAt;

    @TableField("updated_at")
    private Instant updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public ConversationKind getKind() {
        return kind;
    }

    public void setKind(ConversationKind kind) {
        this.kind = kind;
    }

    public Long getFirstUserId() {
        return firstUserId;
    }

    public void setFirstUserId(Long firstUserId) {
        this.firstUserId = firstUserId;
    }

    public Long getSecondUserId() {
        return secondUserId;
    }

    public void setSecondUserId(Long secondUserId) {
        this.secondUserId = secondUserId;
    }

    public boolean isRelationshipActive() {
        return relationshipActive;
    }

    public void setRelationshipActive(boolean relationshipActive) {
        this.relationshipActive = relationshipActive;
    }

    public long getFirstRelationVersion() {
        return firstRelationVersion;
    }

    public void setFirstRelationVersion(long firstRelationVersion) {
        this.firstRelationVersion = firstRelationVersion;
    }

    public long getSecondRelationVersion() {
        return secondRelationVersion;
    }

    public void setSecondRelationVersion(long secondRelationVersion) {
        this.secondRelationVersion = secondRelationVersion;
    }

    public long getLastSeq() {
        return lastSeq;
    }

    public void setLastSeq(long lastSeq) {
        this.lastSeq = lastSeq;
    }

    public long getExpiredBeforeSeq() {
        return expiredBeforeSeq;
    }

    public void setExpiredBeforeSeq(long expiredBeforeSeq) {
        this.expiredBeforeSeq = expiredBeforeSeq;
    }

    public long getLastMentionAllSeq() {
        return lastMentionAllSeq;
    }

    public void setLastMentionAllSeq(long lastMentionAllSeq) {
        this.lastMentionAllSeq = lastMentionAllSeq;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
