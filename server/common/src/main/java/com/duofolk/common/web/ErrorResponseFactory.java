package com.duofolk.common.web;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.observability.LogContext;

public final class ErrorResponseFactory {
    private ErrorResponseFactory() {}

    public static ApiResponse<?> from(ApiException exception) {
        return ApiResponse.failure(exception.error(), exception.getMessage(), exception.data(), LogContext.traceId());
    }

    public static ApiResponse<Void> unauthorized(ErrorCode error, String message) {
        return ApiResponse.failure(error, message, null, LogContext.traceId());
    }
}
