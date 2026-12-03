package com.duofolk.user.agent.dto;

public record AgentView(
        String id, String nickname, String runtime, String status, boolean credentialValid, String cleanupStatus) {}
