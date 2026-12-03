package com.duofolk.common.mq.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

/** An event committed with the business change that produced it. */
@TableName("outbox_event")
public class OutboxEventDO {
    @TableId(value = "event_id", type = IdType.INPUT)
    private String eventId;

    @TableField("topic")
    private String topic;

    @TableField("event_type")
    private String eventType;

    @TableField("schema_version")
    private int schemaVersion;

    @TableField("aggregate_type")
    private String aggregateType;

    @TableField("aggregate_id")
    private String aggregateId;

    @TableField("aggregate_version")
    private String aggregateVersion;

    @TableField("payload")
    private String payload;

    @TableField("occurred_at")
    private Instant occurredAt;

    @TableField("traceparent")
    private String traceparent;

    @TableField("recovery_generation")
    private long recoveryGeneration;

    @TableField("enumeration_cursor")
    private String enumerationCursor;

    @TableField("enumeration_complete")
    private boolean enumerationComplete;

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public String getEventType() {
        return eventType;
    }

    public void setEventType(String eventType) {
        this.eventType = eventType;
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(int schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    public String getAggregateType() {
        return aggregateType;
    }

    public void setAggregateType(String aggregateType) {
        this.aggregateType = aggregateType;
    }

    public String getAggregateId() {
        return aggregateId;
    }

    public void setAggregateId(String aggregateId) {
        this.aggregateId = aggregateId;
    }

    public String getAggregateVersion() {
        return aggregateVersion;
    }

    public void setAggregateVersion(String aggregateVersion) {
        this.aggregateVersion = aggregateVersion;
    }

    public String getPayload() {
        return payload;
    }

    public void setPayload(String payload) {
        this.payload = payload;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(Instant occurredAt) {
        this.occurredAt = occurredAt;
    }

    public String getTraceparent() {
        return traceparent;
    }

    public void setTraceparent(String traceparent) {
        this.traceparent = traceparent;
    }

    public long getRecoveryGeneration() {
        return recoveryGeneration;
    }

    public void setRecoveryGeneration(long recoveryGeneration) {
        this.recoveryGeneration = recoveryGeneration;
    }

    public String getEnumerationCursor() {
        return enumerationCursor;
    }

    public void setEnumerationCursor(String enumerationCursor) {
        this.enumerationCursor = enumerationCursor;
    }

    public boolean isEnumerationComplete() {
        return enumerationComplete;
    }

    public void setEnumerationComplete(boolean enumerationComplete) {
        this.enumerationComplete = enumerationComplete;
    }
}
