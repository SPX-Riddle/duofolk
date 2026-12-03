package com.duofolk.user.friend.dto;

import com.duofolk.user.api.UserProfile;

public record FriendView(UserProfile user, String remark) {}
