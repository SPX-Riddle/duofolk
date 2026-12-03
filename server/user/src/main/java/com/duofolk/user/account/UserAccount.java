package com.duofolk.user.account;

import com.duofolk.user.account.entity.UserAccountRow;
import com.duofolk.user.account.model.AccountStatus;

import java.time.Instant;

public record UserAccount(
        long id,
        String email,
        String passwordHash,
        String nickname,
        String bio,
        String language,
        AccountStatus status,
        long statusVersion,
        long authVersion,
        String banReason,
        Instant bannedAt) {
    static UserAccount from(UserAccountRow row) {
        return new UserAccount(
                row.getId(),
                row.getEmail(),
                row.getPasswordHash(),
                row.getNickname(),
                row.getBio(),
                row.getLanguage(),
                row.getStatus(),
                row.getStatusVersion(),
                row.getAuthVersion(),
                row.getBanReason(),
                row.getBannedAt());
    }

    public UserAccount(
            long id,
            String email,
            String passwordHash,
            String nickname,
            String bio,
            String language,
            AccountStatus status,
            long statusVersion,
            long authVersion) {
        this(id, email, passwordHash, nickname, bio, language, status, statusVersion, authVersion, null, null);
    }

    public UserAccount(
            long id,
            String email,
            String passwordHash,
            String nickname,
            String bio,
            String language,
            AccountStatus status,
            long statusVersion) {
        this(id, email, passwordHash, nickname, bio, language, status, statusVersion, 1, null, null);
    }
}
