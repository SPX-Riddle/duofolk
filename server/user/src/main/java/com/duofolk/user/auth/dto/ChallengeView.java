package com.duofolk.user.auth.dto;

public record ChallengeView(String challengeId, String image, long expiresInSeconds) {}
