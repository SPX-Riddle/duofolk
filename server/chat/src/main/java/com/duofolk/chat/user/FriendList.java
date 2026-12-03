package com.duofolk.chat.user;

import java.util.List;

/** One page of a user's friend IDs; {@code next} is the cursor of the following page, null after the last. */
public record FriendList(String userId, List<String> friendIds, String next) {}
