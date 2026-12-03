package com.duofolk.user.agent.dto;

public record OnboardRequest(String code, String installId, String runtime, ConnectorInfo connector, String name) {
    @Override
    public String toString() {
        return "OnboardRequest[code=redacted]";
    }
}
