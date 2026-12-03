package com.duofolk.chat.user;

import com.duofolk.chat.user.model.AccountStatus;
import com.duofolk.chat.user.model.UserType;

/** {@code id} is the user ID: the only public identity of a human or an Agent. */
public record UserProfile(
        String id,
        UserType type,
        String nickname,
        String language,
        String avatarUrl,
        String bio,
        Owner owner,
        AccountStatus status) {
    public record Owner(String id, String nickname) {}
}
