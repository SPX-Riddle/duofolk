package com.duofolk.common.web;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.observability.LogContext;

/** Success envelopes for controllers; the trace ID comes from the current request. */
public final class ApiResponses {
    private ApiResponses() {}

    public static <T> ApiResponse<T> ok(T data) {
        return ApiResponse.success(data, LogContext.traceId());
    }
}
