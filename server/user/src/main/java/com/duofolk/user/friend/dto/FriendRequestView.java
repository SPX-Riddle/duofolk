package com.duofolk.user.friend.dto;

import com.duofolk.user.api.UserProfile;

import java.time.Instant;

/** {@code peer} is the other user of the request as the caller sees them; absent when it was not read. */
public record FriendRequestView(
        String id, String fromId, String toId, String message, String status, Instant createdAt, UserProfile peer) {
    public FriendRequestView(String id, String fromId, String toId, String message, String status, Instant createdAt) {
        this(id, fromId, toId, message, status, createdAt, null);
    }

    public FriendRequestView withPeer(UserProfile value) {
        return new FriendRequestView(id, fromId, toId, message, status, createdAt, value);
    }
}
