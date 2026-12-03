package com.duofolk.admin.dto;

public record PasswordChangeRequest(String oldPassword, String newPassword) {}
