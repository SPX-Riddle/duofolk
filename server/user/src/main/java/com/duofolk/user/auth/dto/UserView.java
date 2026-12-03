package com.duofolk.user.auth.dto;

import com.duofolk.user.account.UserAccount;

public record UserView(String id, String type, String nickname, String language) {
    public static UserView from(UserAccount account) {
        return new UserView(Long.toString(account.id()), "human", account.nickname(), account.language());
    }
}
