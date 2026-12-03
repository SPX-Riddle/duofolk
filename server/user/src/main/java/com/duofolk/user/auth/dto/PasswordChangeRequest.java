package com.duofolk.user.auth.dto;

public record PasswordChangeRequest(String oldPassword, String newPassword) {
    @Override
    public String toString() {
        return "PasswordChange[redacted]";
    }
}
