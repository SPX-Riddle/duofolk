package com.duofolk.admin.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record ManagementResult(
        String operationId, String status, Integer errorCode, JsonNode result, boolean retryRequired) {}
