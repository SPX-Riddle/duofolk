package com.duofolk.user.account.entity;

import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.account.model.UserType;

/** A public profile joined with its Agent owner. */
public class UserProfileRow {
    private Long id;
    private UserType type;
    private String nickname;
    private String language;
    private String avatarKey;
    private String bio;
    private Long ownerId;
    private String ownerNickname;
    private AccountStatus status;
    private long statusVersion;
    private long profileVersion;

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

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public String getAvatarKey() {
        return avatarKey;
    }

    public void setAvatarKey(String avatarKey) {
        this.avatarKey = avatarKey;
    }

    public String getBio() {
        return bio;
    }

    public void setBio(String bio) {
        this.bio = bio;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public String getOwnerNickname() {
        return ownerNickname;
    }

    public void setOwnerNickname(String ownerNickname) {
        this.ownerNickname = ownerNickname;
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

    public long getProfileVersion() {
        return profileVersion;
    }

    public void setProfileVersion(long profileVersion) {
        this.profileVersion = profileVersion;
    }
}
