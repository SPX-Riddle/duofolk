package com.duofolk.chat.attachment.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.attachment.model.ObjectState;

import java.time.Instant;

/** A stored object; message attachments reference it. */
@TableName("attachment_object")
public class AttachmentObjectDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("id")
    private long id;

    @TableField("instance_namespace")
    private String instanceNamespace;

    @TableField("uploader_id")
    private long uploaderId;

    @TableField("sha256")
    private String sha256;

    @TableField("actual_bytes")
    private long actualBytes;

    @TableField("object_key")
    private String objectKey;

    @TableField("state")
    private ObjectState state;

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

    public String getInstanceNamespace() {
        return instanceNamespace;
    }

    public void setInstanceNamespace(String instanceNamespace) {
        this.instanceNamespace = instanceNamespace;
    }

    public long getUploaderId() {
        return uploaderId;
    }

    public void setUploaderId(long uploaderId) {
        this.uploaderId = uploaderId;
    }

    public String getSha256() {
        return sha256;
    }

    public void setSha256(String sha256) {
        this.sha256 = sha256;
    }

    public long getActualBytes() {
        return actualBytes;
    }

    public void setActualBytes(long actualBytes) {
        this.actualBytes = actualBytes;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public void setObjectKey(String objectKey) {
        this.objectKey = objectKey;
    }

    public ObjectState getState() {
        return state;
    }

    public void setState(ObjectState state) {
        this.state = state;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
