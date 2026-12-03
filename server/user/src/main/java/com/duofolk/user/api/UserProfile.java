package com.duofolk.user.api;

/** {@code id} is the user ID: the only public identity of a human or an Agent. */
public record UserProfile(
        String id,
        String type,
        String nickname,
        String language,
        String avatarUrl,
        String bio,
        Owner owner,
        String status) {
    public record Owner(String id, String nickname) {}
}
