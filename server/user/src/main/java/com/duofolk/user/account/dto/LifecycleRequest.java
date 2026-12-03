package com.duofolk.user.account.dto;

import java.time.Instant;

public record LifecycleRequest(String operationId, Instant requestCreatedAt) {}
