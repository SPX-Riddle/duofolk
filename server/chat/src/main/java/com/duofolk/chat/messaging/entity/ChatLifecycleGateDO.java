package com.duofolk.chat.messaging.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.user.model.AccountStatus;

@TableName("chat_lifecycle_gate")
public class ChatLifecycleGateDO {
    @TableId(type = IdType.INPUT)
    private long userId;

    @TableField("status_version")
    private long statusVersion;

    @TableField("status")
    private AccountStatus status;

    public long getUserId() {
        return userId;
    }

    public void setUserId(long userId) {
        this.userId = userId;
    }

    public long getStatusVersion() {
        return statusVersion;
    }

    public void setStatusVersion(long statusVersion) {
        this.statusVersion = statusVersion;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public void setStatus(AccountStatus status) {
        this.status = status;
    }
}
