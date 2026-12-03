package com.duofolk.user.auth.dto;

public record EmailCodeRequest(String email, String purpose, String inviteCode, String captchaToken) {}
