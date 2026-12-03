package com.duofolk.common.mq.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

/** Destination-side deduplication of a consumed event. */
@TableName("consumed_event")
public class ConsumedEventDO {
    @TableField("consumer")
    private String consumer;

    @TableField("event_id")
    private String eventId;

    @TableField("target_key")
    private String targetKey;

    @TableField("completed_at")
    private Instant completedAt;

    public String getConsumer() {
        return consumer;
    }

    public void setConsumer(String consumer) {
        this.consumer = consumer;
    }

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }

    public String getTargetKey() {
        return targetKey;
    }

    public void setTargetKey(String targetKey) {
        this.targetKey = targetKey;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }
}
