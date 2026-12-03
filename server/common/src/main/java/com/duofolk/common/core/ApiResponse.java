package com.duofolk.common.core;

import com.fasterxml.jackson.annotation.JsonInclude;

public record ApiResponse<T>(
        int code,
        String message,
        @JsonInclude(JsonInclude.Include.ALWAYS) T data,
        String traceId) {
    public static <T> ApiResponse<T> success(T data, String traceId) {
        return new ApiResponse<>(200, "success", data, traceId);
    }

    public static <T> ApiResponse<T> failure(ErrorCode error, String message, T data, String traceId) {
        return new ApiResponse<>(error.code(), message, data, traceId);
    }
}
