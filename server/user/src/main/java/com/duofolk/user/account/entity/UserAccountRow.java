package com.duofolk.user.account.entity;

import com.duofolk.user.account.model.AccountStatus;

import java.time.Instant;

/** One row of the account join used by authentication and profile reads. */
public class UserAccountRow {
    private Long id;
    private String email;
    private String passwordHash;
    private String nickname;
    private String bio;
    private String language;
    private AccountStatus status;
    private long statusVersion;
    private long authVersion;
    private String banReason;
    private Instant bannedAt;
    private boolean pendingAuth;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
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

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public void setStatus(AccountStatus status) {
        this.status = status;
    }

    public long getStatusVersion() {
        return statusVersion;
    }

    public void setStatusVersion(long statusVersion) {
        this.statusVersion = statusVersion;
    }

    public long getAuthVersion() {
        return authVersion;
    }

    public void setAuthVersion(long authVersion) {
        this.authVersion = authVersion;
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

    /** Whether a credential change holds this account's sessions; read with the account's row lock. */
    public boolean isPendingAuth() {
        return pendingAuth;
    }

    public void setPendingAuth(boolean pendingAuth) {
        this.pendingAuth = pendingAuth;
    }
}
