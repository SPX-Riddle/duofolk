package com.duofolk.user.account.dto;

import java.util.List;

public record ManagementCommand(
        String operationId,
        String action,
        String userId,
        String reason,
        Integer limit,
        Integer count,
        String note,
        String batchId,
        List<String> codes) {}
