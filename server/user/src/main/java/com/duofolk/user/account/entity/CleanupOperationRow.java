package com.duofolk.user.account.entity;

/** An event a receipt names: whether it is an Agent's deactivation, and its operation, Agent and version. */
public class CleanupOperationRow {
    private boolean deactivation;
    private String operationId;
    private String aggregateId;
    private String aggregateVersion;

    public boolean isDeactivation() {
        return deactivation;
    }

    public void setDeactivation(boolean deactivation) {
        this.deactivation = deactivation;
    }

    public String getOperationId() {
        return operationId;
    }

    public void setOperationId(String operationId) {
        this.operationId = operationId;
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
}
