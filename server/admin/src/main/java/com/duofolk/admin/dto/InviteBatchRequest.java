package com.duofolk.admin.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public record InviteBatchRequest(
        String operationId, @Min(1) @Max(1000) int count, String note) {}
