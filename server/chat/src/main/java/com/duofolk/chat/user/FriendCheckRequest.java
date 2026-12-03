package com.duofolk.chat.user;

import java.util.List;

/** One friendship question per pair; the user service answers them in request order. */
public record FriendCheckRequest(List<Pair> pairs) {
    public record Pair(String userId, String friendId) {}
}
