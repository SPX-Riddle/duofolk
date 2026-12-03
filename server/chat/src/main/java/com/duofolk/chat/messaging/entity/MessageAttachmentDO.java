package com.duofolk.chat.messaging.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.attachment.model.AttachmentPurpose;
import com.duofolk.chat.attachment.model.ReferenceState;

import java.time.Instant;

@TableName("message_attachment")
public class MessageAttachmentDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("id")
    private long id;

    @TableField("message_id")
    private long messageId;

    @TableField("object_id")
    private long objectId;

    @TableField("name")
    private String name;

    @TableField("mime_type")
    private String mimeType;

    @TableField("purpose")
    private AttachmentPurpose purpose;

    @TableField("state")
    private ReferenceState state;

    @TableField("published_at")
    private Instant publishedAt;

    @TableField("expires_at")
    private Instant expiresAt;

    @TableField("size_bytes")
    private long sizeBytes;

    @TableField("sha256")
    private String sha256;

    @TableField("source_conversation_id")
    private Long sourceConversationId;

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

    public long getMessageId() {
        return messageId;
    }

    public void setMessageId(long messageId) {
        this.messageId = messageId;
    }

    public long getObjectId() {
        return objectId;
    }

    public void setObjectId(long objectId) {
        this.objectId = objectId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getMimeType() {
        return mimeType;
    }

    public void setMimeType(String mimeType) {
        this.mimeType = mimeType;
    }

    public AttachmentPurpose getPurpose() {
        return purpose;
    }

    public void setPurpose(AttachmentPurpose purpose) {
        this.purpose = purpose;
    }

    public ReferenceState getState() {
        return state;
    }

    public void setState(ReferenceState state) {
        this.state = state;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public void setPublishedAt(Instant publishedAt) {
        this.publishedAt = publishedAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public void setSizeBytes(long sizeBytes) {
        this.sizeBytes = sizeBytes;
    }

    public String getSha256() {
        return sha256;
    }

    public void setSha256(String sha256) {
        this.sha256 = sha256;
    }

    public Long getSourceConversationId() {
        return sourceConversationId;
    }

    public void setSourceConversationId(Long sourceConversationId) {
        this.sourceConversationId = sourceConversationId;
    }
}
