package com.duofolk.user.account.entity;

import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.account.model.UserType;
import com.duofolk.user.agent.model.BanSource;
import com.duofolk.user.agent.model.CleanupStatus;

import java.time.Instant;

/** One administrator search result, including the optional Agent columns. */
public class AdminUserRow {
    private Long id;
    private UserType type;
    private String nickname;
    private AccountStatus status;
    private Integer agentLimit;
    private String banReason;
    private Instant bannedAt;
    private Instant createdAt;
    private String email;
    private Long ownerId;
    private String runtimeKind;
    private BanSource banSource;
    private CleanupStatus cleanupStatus;
    private int agentCount;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public UserType getType() {
        return type;
    }

    public void setType(UserType type) {
        this.type = type;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public void setStatus(AccountStatus status) {
        this.status = status;
    }

    public Integer getAgentLimit() {
        return agentLimit;
    }

    public void setAgentLimit(Integer agentLimit) {
        this.agentLimit = agentLimit;
    }

    public String getBanReason() {
        return banReason;
    }

    public void setBanReason(String banReason) {
        this.banReason = banReason;
    }

    public Instant getBannedAt() {
        return bannedAt;
    }

    public void setBannedAt(Instant bannedAt) {
        this.bannedAt = bannedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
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

    public BanSource getBanSource() {
        return banSource;
    }

    public void setBanSource(BanSource banSource) {
        this.banSource = banSource;
    }

    public CleanupStatus getCleanupStatus() {
        return cleanupStatus;
    }

    public void setCleanupStatus(CleanupStatus cleanupStatus) {
        this.cleanupStatus = cleanupStatus;
    }

    public int getAgentCount() {
        return agentCount;
    }

    public void setAgentCount(int agentCount) {
        this.agentCount = agentCount;
    }
}
