package com.duofolk.chat.events.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.events.model.AccountEventState;

/** One received account event, written in the transaction that applies it; its event ID deduplicates deliveries. */
@TableName("chat_account_event")
public class ChatAccountEventDO {
    @TableId(value = "task_id", type = IdType.INPUT)
    private String taskId;

    @TableField("event_id")
    private String eventId;

    @TableField("event_type")
    private String eventType;

    @TableField("payload")
    private String payload;

    @TableField("recovery_generation")
    private long recoveryGeneration;

    @TableField("state")
    private AccountEventState state;

    public String getTaskId() {
        return taskId;
    }

    public void setTaskId(String taskId) {
        this.taskId = taskId;
    }

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public void setEventType(String eventType) {
        this.eventType = eventType;
    }

    public String getPayload() {
        return payload;
    }

    public void setPayload(String payload) {
        this.payload = payload;
    }

    public long getRecoveryGeneration() {
        return recoveryGeneration;
    }

    public void setRecoveryGeneration(long recoveryGeneration) {
        this.recoveryGeneration = recoveryGeneration;
    }

    public AccountEventState getState() {
        return state;
    }

    public void setState(AccountEventState state) {
        this.state = state;
    }
}
