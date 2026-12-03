package com.duofolk.admin;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;

final class AdminErrors {
    private AdminErrors() {}

    static ApiException error(ProtocolError code, String message) {
        return new ApiException(ErrorCode.fromCode(code.code), message);
    }

    static ApiException invalid(String message) {
        return new ApiException(ErrorCode.INVALID_ARGUMENT, message);
    }

    static ApiException unavailable() {
        return new ApiException(
                ErrorCode.AUTH_SERVICE_UNAVAILABLE, "Administrator authentication is temporarily unavailable");
    }
}
