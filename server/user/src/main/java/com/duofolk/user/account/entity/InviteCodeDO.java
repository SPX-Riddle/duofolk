package com.duofolk.user.account.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.user.account.model.InviteStatus;

import java.time.Instant;

@TableName("invite_code")
public class InviteCodeDO {
    @TableId(value = "code", type = IdType.INPUT)
    private String code;

    @TableField("batch_id")
    private String batchId;

    @TableField("status")
    private InviteStatus status;

    @TableField("used_by")
    private Long usedBy;

    @TableField("used_email")
    private String usedEmail;

    @TableField("used_at")
    private Instant usedAt;

    @TableField("created_at")
    private Instant createdAt;

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getBatchId() {
        return batchId;
    }

    public void setBatchId(String batchId) {
        this.batchId = batchId;
    }

    public InviteStatus getStatus() {
        return status;
    }

    public void setStatus(InviteStatus status) {
        this.status = status;
    }

    public Long getUsedBy() {
        return usedBy;
    }

    public void setUsedBy(Long usedBy) {
        this.usedBy = usedBy;
    }

    public String getUsedEmail() {
        return usedEmail;
    }

    public void setUsedEmail(String usedEmail) {
        this.usedEmail = usedEmail;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    public void setUsedAt(Instant usedAt) {
        this.usedAt = usedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
