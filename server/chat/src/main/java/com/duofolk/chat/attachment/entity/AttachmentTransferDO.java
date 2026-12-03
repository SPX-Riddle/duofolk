package com.duofolk.chat.attachment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.attachment.model.TransferState;

import java.time.Instant;

/** Tracks a written object key until it is bound or deleted, so no stored object is leaked. */
@TableName("attachment_transfer")
public class AttachmentTransferDO {
    @TableId(value = "object_key", type = IdType.INPUT)
    private String objectKey;

    @TableField("conversation_id")
    private long conversationId;

    @TableField("upload_id")
    private long uploadId;

    @TableField("state")
    private TransferState state;

    @TableField("created_at")
    private Instant createdAt;

    public String getObjectKey() {
        return objectKey;
    }

    public void setObjectKey(String objectKey) {
        this.objectKey = objectKey;
    }

    public long getConversationId() {
        return conversationId;
    }

    public void setConversationId(long conversationId) {
        this.conversationId = conversationId;
    }

    public long getUploadId() {
        return uploadId;
    }

    public void setUploadId(long uploadId) {
        this.uploadId = uploadId;
    }

    public TransferState getState() {
        return state;
    }

    public void setState(TransferState state) {
        this.state = state;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
