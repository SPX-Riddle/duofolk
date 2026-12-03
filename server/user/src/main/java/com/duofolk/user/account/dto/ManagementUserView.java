package com.duofolk.user.account.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record ManagementUserView(
        String id,
        String type,
        String nickname,
        String status,
        String email,
        String ownerId,
        String runtime,
        Integer agentLimit,
        String banReason,
        Instant bannedAt,
        Instant createdAt,
        String banSource,
        String cleanupStatus,
        int agentCount) {}
