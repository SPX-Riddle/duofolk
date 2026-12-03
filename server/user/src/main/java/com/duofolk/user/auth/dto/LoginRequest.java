package com.duofolk.user.auth.dto;

public record LoginRequest(String email, String password, String captchaToken) {}
