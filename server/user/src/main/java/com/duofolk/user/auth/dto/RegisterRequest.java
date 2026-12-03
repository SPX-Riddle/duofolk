package com.duofolk.user.auth.dto;

public record RegisterRequest(String email, String code, String password, String nickname, String inviteCode) {}
