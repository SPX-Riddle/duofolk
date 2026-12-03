package com.duofolk.chat.messaging.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.messaging.model.WarningState;

import java.time.Instant;

@TableName("chat_warning")
public class ChatWarningDO {
    @TableId(type = IdType.INPUT)
    private String operationId;

    @TableField("user_id")
    private long userId;

    @TableField("owner_id")
    private Long ownerId;

    @TableField("digest")
    private String digest;

    @TableField("text")
    private String text;

    @TableField("state")
    private WarningState state;

    @TableField("created_at")
    private Instant createdAt;

    public String getOperationId() {
        return operationId;
    }

    public void setOperationId(String operationId) {
        this.operationId = operationId;
    }

    public long getUserId() {
        return userId;
    }

    public void setUserId(long userId) {
        this.userId = userId;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public String getDigest() {
        return digest;
    }

    public void setDigest(String digest) {
        this.digest = digest;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public WarningState getState() {
        return state;
    }

    public void setState(WarningState state) {
        this.state = state;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
