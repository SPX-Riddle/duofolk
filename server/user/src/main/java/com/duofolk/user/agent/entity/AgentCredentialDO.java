package com.duofolk.user.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("agent_credential")
public class AgentCredentialDO {
    @TableId(value = "agent_id", type = IdType.INPUT)
    private Long agentId;

    @TableField("token_plaintext")
    private byte[] tokenPlaintext;

    @TableField("token_digest")
    private byte[] tokenDigest;

    @TableField("created_at")
    private Instant createdAt;

    public Long getAgentId() {
        return agentId;
    }

    public void setAgentId(Long agentId) {
        this.agentId = agentId;
    }

    public byte[] getTokenPlaintext() {
        return tokenPlaintext;
    }

    public void setTokenPlaintext(byte[] tokenPlaintext) {
        this.tokenPlaintext = tokenPlaintext;
    }

    public byte[] getTokenDigest() {
        return tokenDigest;
    }

    public void setTokenDigest(byte[] tokenDigest) {
        this.tokenDigest = tokenDigest;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
