package com.duofolk.user.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("onboarding_code")
public class OnboardingCodeDO {
    @TableId(value = "code_digest", type = IdType.INPUT)
    private byte[] codeDigest;

    @TableField("operation_id")
    private String operationId;

    @TableField("owner_id")
    private Long ownerId;

    @TableField("agent_id")
    private Long agentId;

    @TableField("install_id")
    private String installId;

    @TableField("expires_at")
    private Instant expiresAt;

    @TableField("used_at")
    private Instant usedAt;

    @TableField("revoked")
    private boolean revoked;

    @TableField("target_agent_id")
    private Long targetAgentId;

    @TableField("connector_os")
    private String connectorOs;

    @TableField("connector_arch")
    private String connectorArch;

    @TableField("connector_version")
    private String connectorVersion;

    @TableField("created_at")
    private Instant createdAt;

    public byte[] getCodeDigest() {
        return codeDigest;
    }

    public void setCodeDigest(byte[] codeDigest) {
        this.codeDigest = codeDigest;
    }

    public String getOperationId() {
        return operationId;
    }

    public void setOperationId(String operationId) {
        this.operationId = operationId;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public Long getAgentId() {
        return agentId;
    }

    public void setAgentId(Long agentId) {
        this.agentId = agentId;
    }

    public String getInstallId() {
        return installId;
    }

    public void setInstallId(String installId) {
        this.installId = installId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    public void setUsedAt(Instant usedAt) {
        this.usedAt = usedAt;
    }

    public boolean isRevoked() {
        return revoked;
    }

    public void setRevoked(boolean revoked) {
        this.revoked = revoked;
    }

    public Long getTargetAgentId() {
        return targetAgentId;
    }

    public void setTargetAgentId(Long targetAgentId) {
        this.targetAgentId = targetAgentId;
    }

    public String getConnectorOs() {
        return connectorOs;
    }

    public void setConnectorOs(String connectorOs) {
        this.connectorOs = connectorOs;
    }

    public String getConnectorArch() {
        return connectorArch;
    }

    public void setConnectorArch(String connectorArch) {
        this.connectorArch = connectorArch;
    }

    public String getConnectorVersion() {
        return connectorVersion;
    }

    public void setConnectorVersion(String connectorVersion) {
        this.connectorVersion = connectorVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
