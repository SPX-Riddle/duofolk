package com.duofolk.user.agent.dto;

import java.time.Instant;

public record OnboardingCodeView(String code, String operationId, Instant expiresAt, String instruction) {
    @Override
    public String toString() {
        return "OnboardingCode[operationId=" + operationId + ", code=redacted]";
    }
}
