package com.duofolk.user.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.user.agent.model.AgentStatus;
import com.duofolk.user.agent.model.BanSource;
import com.duofolk.user.agent.model.CleanupStatus;

import java.time.Instant;

@TableName("agent")
public class AgentDO {
    @TableId(type = IdType.INPUT)
    private Long id;

    @TableField("owner_id")
    private Long ownerId;

    @TableField("runtime_kind")
    private String runtimeKind;

    @TableField("runtime_version")
    private String runtimeVersion;

    @TableField("status")
    private AgentStatus status;

    @TableField("status_version")
    private long statusVersion;

    @TableField("cleanup_operation_id")
    private String cleanupOperationId;

    @TableField("cleanup_status")
    private CleanupStatus cleanupStatus;

    @TableField("ban_source")
    private BanSource banSource;

    @TableField("created_at")
    private Instant createdAt;

    @TableField("updated_at")
    private Instant updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public String getRuntimeKind() {
        return runtimeKind;
    }

    public void setRuntimeKind(String runtimeKind) {
        this.runtimeKind = runtimeKind;
    }

    public String getRuntimeVersion() {
        return runtimeVersion;
    }

    public void setRuntimeVersion(String runtimeVersion) {
        this.runtimeVersion = runtimeVersion;
    }

    public AgentStatus getStatus() {
        return status;
    }

    public void setStatus(AgentStatus status) {
        this.status = status;
    }

    public long getStatusVersion() {
        return statusVersion;
    }

    public void setStatusVersion(long statusVersion) {
        this.statusVersion = statusVersion;
    }

    public String getCleanupOperationId() {
        return cleanupOperationId;
    }

    public void setCleanupOperationId(String cleanupOperationId) {
        this.cleanupOperationId = cleanupOperationId;
    }

    public CleanupStatus getCleanupStatus() {
        return cleanupStatus;
    }

    public void setCleanupStatus(CleanupStatus cleanupStatus) {
        this.cleanupStatus = cleanupStatus;
    }

    public BanSource getBanSource() {
        return banSource;
    }

    public void setBanSource(BanSource banSource) {
        this.banSource = banSource;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
