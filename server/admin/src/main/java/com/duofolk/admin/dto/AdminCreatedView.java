package com.duofolk.admin.dto;

public record AdminCreatedView(AdminView admin, String initialPassword) {
    @Override
    public String toString() {
        return "Created[initialPassword=redacted]";
    }
}
