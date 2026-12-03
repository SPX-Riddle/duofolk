package com.duofolk.user.auth.dto;

public record PasswordResetRequest(String email, String code, String newPassword, String captchaToken) {
    @Override
    public String toString() {
        return "PasswordReset[redacted]";
    }
}
