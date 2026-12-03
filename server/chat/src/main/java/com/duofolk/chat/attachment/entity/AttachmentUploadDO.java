package com.duofolk.chat.attachment.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.attachment.model.AttachmentPurpose;
import com.duofolk.chat.attachment.model.UploadState;

import java.time.Instant;

/** An upload intent and, once verified, the object it resolved to. */
@TableName("attachment_upload")
public class AttachmentUploadDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("id")
    private long id;

    @TableField("uploader_id")
    private long uploaderId;

    @TableField("client_request_id")
    private String clientRequestId;

    @TableField("object_key")
    private String objectKey;

    @TableField("declared_bytes")
    private long declaredBytes;

    @TableField("declared_sha256")
    private String declaredSha256;

    @TableField("name")
    private String name;

    @TableField("mime_type")
    private String mimeType;

    @TableField("purpose")
    private AttachmentPurpose purpose;

    @TableField("turn_id")
    private Long turnId;

    @TableField("state")
    private UploadState state;

    @TableField("verified_object_id")
    private Long verifiedObjectId;

    @TableField("bound_message_id")
    private Long boundMessageId;

    @TableField("expires_at")
    private Instant expiresAt;

    @TableField("capability_hash")
    private String capabilityHash;

    @TableField("upload_started_at")
    private Instant uploadStartedAt;

    @TableField("created_at")
    private Instant createdAt;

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

    public long getUploaderId() {
        return uploaderId;
    }

    public void setUploaderId(long uploaderId) {
        this.uploaderId = uploaderId;
    }

    public String getClientRequestId() {
        return clientRequestId;
    }

    public void setClientRequestId(String clientRequestId) {
        this.clientRequestId = clientRequestId;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public void setObjectKey(String objectKey) {
        this.objectKey = objectKey;
    }

    public long getDeclaredBytes() {
        return declaredBytes;
    }

    public void setDeclaredBytes(long declaredBytes) {
        this.declaredBytes = declaredBytes;
    }

    public String getDeclaredSha256() {
        return declaredSha256;
    }

    public void setDeclaredSha256(String declaredSha256) {
        this.declaredSha256 = declaredSha256;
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

    public Long getTurnId() {
        return turnId;
    }

    public void setTurnId(Long turnId) {
        this.turnId = turnId;
    }

    public UploadState getState() {
        return state;
    }

    public void setState(UploadState state) {
        this.state = state;
    }

    public Long getVerifiedObjectId() {
        return verifiedObjectId;
    }

    public void setVerifiedObjectId(Long verifiedObjectId) {
        this.verifiedObjectId = verifiedObjectId;
    }

    public Long getBoundMessageId() {
        return boundMessageId;
    }

    public void setBoundMessageId(Long boundMessageId) {
        this.boundMessageId = boundMessageId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public String getCapabilityHash() {
        return capabilityHash;
    }

    public void setCapabilityHash(String capabilityHash) {
        this.capabilityHash = capabilityHash;
    }

    public Instant getUploadStartedAt() {
        return uploadStartedAt;
    }

    public void setUploadStartedAt(Instant uploadStartedAt) {
        this.uploadStartedAt = uploadStartedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
