package com.duofolk.chat.user;

/** The answer to one pair; {@code reason} is {@code NOT_FRIENDS} when the pair is not friends. */
public record FriendCheckResponse(String userId, String friendId, boolean friends, String reason) {}
