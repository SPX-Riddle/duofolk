package com.duofolk.user.agent.model;

public enum OnboardingState {
    PENDING("pending"),
    COMPLETED("completed"),
    EXPIRED("expired"),
    REVOKED("revoked");

    private final String value;

    OnboardingState(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
