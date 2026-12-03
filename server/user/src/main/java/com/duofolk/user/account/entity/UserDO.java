package com.duofolk.user.account.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.account.model.UserType;

import java.time.Instant;

@TableName("`user`")
public class UserDO {
    @TableId(type = IdType.INPUT)
    private Long id;

    @TableField("type")
    private UserType type;

    @TableField("status")
    private AccountStatus status;

    @TableField("nickname")
    private String nickname;

    @TableField("bio")
    private String bio;

    @TableField("avatar_key")
    private String avatarKey;

    @TableField("language")
    private String language;

    @TableField("status_version")
    private long statusVersion;

    @TableField("profile_version")
    private long profileVersion;

    @TableField("relation_version")
    private long relationVersion;

    @TableField("agent_limit")
    private Integer agentLimit;

    @TableField("ban_reason")
    private String banReason;

    @TableField("banned_at")
    private Instant bannedAt;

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

    public UserType getType() {
        return type;
    }

    public void setType(UserType type) {
        this.type = type;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public void setStatus(AccountStatus status) {
        this.status = status;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public String getBio() {
        return bio;
    }

    public void setBio(String bio) {
        this.bio = bio;
    }

    public String getAvatarKey() {
        return avatarKey;
    }

    public void setAvatarKey(String avatarKey) {
        this.avatarKey = avatarKey;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public long getStatusVersion() {
        return statusVersion;
    }

    public void setStatusVersion(long statusVersion) {
        this.statusVersion = statusVersion;
    }

    public long getProfileVersion() {
        return profileVersion;
    }

    public void setProfileVersion(long profileVersion) {
        this.profileVersion = profileVersion;
    }

    public long getRelationVersion() {
        return relationVersion;
    }

    public void setRelationVersion(long relationVersion) {
        this.relationVersion = relationVersion;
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

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
