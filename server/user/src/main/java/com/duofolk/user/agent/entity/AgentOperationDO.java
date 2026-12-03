package com.duofolk.user.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.user.agent.model.AgentOperationStatus;

import java.time.Instant;

@TableName("agent_operation")
public class AgentOperationDO {
    @TableId(value = "operation_id", type = IdType.INPUT)
    private String operationId;

    @TableField("agent_id")
    private long agentId;

    @TableField("owner_id")
    private long ownerId;

    @TableField("request_created_at")
    private Instant requestCreatedAt;

    @TableField("status_version")
    private long statusVersion;

    @TableField("status")
    private AgentOperationStatus status;

    @TableField("completed_at")
    private Instant completedAt;

    @TableField("created_at")
    private Instant createdAt;

    public String getOperationId() {
        return operationId;
    }

    public void setOperationId(String operationId) {
        this.operationId = operationId;
    }

    public long getAgentId() {
        return agentId;
    }

    public void setAgentId(long agentId) {
        this.agentId = agentId;
    }

    public long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(long ownerId) {
        this.ownerId = ownerId;
    }

    public Instant getRequestCreatedAt() {
        return requestCreatedAt;
    }

    public void setRequestCreatedAt(Instant requestCreatedAt) {
        this.requestCreatedAt = requestCreatedAt;
    }

    public long getStatusVersion() {
        return statusVersion;
    }

    public void setStatusVersion(long statusVersion) {
        this.statusVersion = statusVersion;
    }

    public AgentOperationStatus getStatus() {
        return status;
    }

    public void setStatus(AgentOperationStatus status) {
        this.status = status;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
