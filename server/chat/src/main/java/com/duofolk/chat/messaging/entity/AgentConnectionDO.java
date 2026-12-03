package com.duofolk.chat.messaging.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

/** The Agent's one current connection; a newer hello replaces it. */
@TableName("agent_connection")
public class AgentConnectionDO {
    @TableId(value = "agent_id", type = IdType.INPUT)
    private long agentId;

    @TableField("connection_id")
    private String connectionId;

    @TableField("connector_instance_id")
    private String connectorInstanceId;

    @TableField("replica_id")
    private String replicaId;

    @TableField("account_status_version")
    private long accountStatusVersion;

    @TableField("connected_at")
    private Instant connectedAt;

    @TableField("connector_version")
    private String connectorVersion;

    public long getAgentId() {
        return agentId;
    }

    public void setAgentId(long agentId) {
        this.agentId = agentId;
    }

    public String getConnectionId() {
        return connectionId;
    }

    public void setConnectionId(String connectionId) {
        this.connectionId = connectionId;
    }

    public String getConnectorInstanceId() {
        return connectorInstanceId;
    }

    public void setConnectorInstanceId(String connectorInstanceId) {
        this.connectorInstanceId = connectorInstanceId;
    }

    public String getReplicaId() {
        return replicaId;
    }

    public void setReplicaId(String replicaId) {
        this.replicaId = replicaId;
    }

    public long getAccountStatusVersion() {
        return accountStatusVersion;
    }

    public void setAccountStatusVersion(long accountStatusVersion) {
        this.accountStatusVersion = accountStatusVersion;
    }

    public Instant getConnectedAt() {
        return connectedAt;
    }

    public void setConnectedAt(Instant connectedAt) {
        this.connectedAt = connectedAt;
    }

    public String getConnectorVersion() {
        return connectorVersion;
    }

    public void setConnectorVersion(String connectorVersion) {
        this.connectorVersion = connectorVersion;
    }
}
