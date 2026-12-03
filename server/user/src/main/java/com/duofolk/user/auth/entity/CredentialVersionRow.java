package com.duofolk.user.auth.entity;

/** An Agent credential digest with the versions its cached authentication depends on. */
public class CredentialVersionRow {
    private long agentId;
    private String digest;
    private long statusVersion;
    private long ownerStatusVersion;

    public long getAgentId() {
        return agentId;
    }

    public void setAgentId(long agentId) {
        this.agentId = agentId;
    }

    public String getDigest() {
        return digest;
    }

    public void setDigest(String digest) {
        this.digest = digest;
    }

    public long getStatusVersion() {
        return statusVersion;
    }

    public void setStatusVersion(long statusVersion) {
        this.statusVersion = statusVersion;
    }

    public long getOwnerStatusVersion() {
        return ownerStatusVersion;
    }

    public void setOwnerStatusVersion(long ownerStatusVersion) {
        this.ownerStatusVersion = ownerStatusVersion;
    }
}
