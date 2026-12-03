package com.duofolk.chat.user;

/** An Agent as the user service reports it to internal callers. */
public record AgentSummary(String id, String ownerId, String status, String runtimeKind, String nickname) {}
