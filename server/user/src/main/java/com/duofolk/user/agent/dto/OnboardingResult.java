package com.duofolk.user.agent.dto;

public record OnboardingResult(
        AgentIdentity agent, OwnerView owner, String credential, boolean replayed, String operationId) {
    @Override
    public String toString() {
        return "OnboardingResult[operationId=" + operationId + ", credential=redacted]";
    }
}
