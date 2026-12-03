package com.duofolk.user.account.dto;

public record DeactivateRequest(String password) {
    @Override
    public String toString() {
        return "Deactivate[redacted]";
    }
}
