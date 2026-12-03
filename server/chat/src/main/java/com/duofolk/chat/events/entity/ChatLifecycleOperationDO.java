package com.duofolk.chat.events.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.user.model.AccountStatus;

/** Progress of one account status change through the conversations the user is a member of. */
@TableName("chat_lifecycle_operation")
public class ChatLifecycleOperationDO {
    @TableId(value = "event_id", type = IdType.INPUT)
    private String eventId;

    @TableField("task_id")
    private String taskId;

    @TableField("user_id")
    private long userId;

    @TableField("status_version")
    private long statusVersion;

    @TableField("status")
    private AccountStatus status;

    /** The highest conversation already worked through. */
    @TableField("cursor_conversation")
    private long cursorConversation;

    @TableField("completed")
    private boolean completed;

    @TableField("receipt_pending")
    private boolean receiptPending;

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }

    public String getTaskId() {
        return taskId;
    }

    public void setTaskId(String taskId) {
        this.taskId = taskId;
    }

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

    public long getCursorConversation() {
        return cursorConversation;
    }

    public void setCursorConversation(long cursorConversation) {
        this.cursorConversation = cursorConversation;
    }

    public boolean isCompleted() {
        return completed;
    }

    public void setCompleted(boolean completed) {
        this.completed = completed;
    }

    public boolean isReceiptPending() {
        return receiptPending;
    }

    public void setReceiptPending(boolean receiptPending) {
        this.receiptPending = receiptPending;
    }
}
