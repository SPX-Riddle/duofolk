package com.duofolk.common.core;

import com.duofolk.common.core.protocol.ProtocolError;

import java.util.Arrays;

public record ErrorCode(int code, String name) {
    public static final ErrorCode AUTH_REQUIRED = registered(ProtocolError.AUTH_REQUIRED);
    public static final ErrorCode AUTH_SERVICE_UNAVAILABLE = registered(ProtocolError.AUTH_SERVICE_UNAVAILABLE);
    public static final ErrorCode CREDENTIAL_INVALID = registered(ProtocolError.CREDENTIAL_INVALID);
    public static final ErrorCode FORBIDDEN = registered(ProtocolError.FORBIDDEN);
    public static final ErrorCode INVALID_ARGUMENT = registered(ProtocolError.INVALID_ARGUMENT);
    public static final ErrorCode INTERNAL = registered(ProtocolError.INTERNAL);
    public static final ErrorCode RATE_LIMITED = registered(ProtocolError.RATE_LIMITED);
    public static final ErrorCode NOT_FRIENDS = registered(ProtocolError.NOT_FRIENDS);

    public static final ErrorCode UNAVAILABLE = registered(ProtocolError.UNAVAILABLE);

    private static ErrorCode registered(ProtocolError value) {
        return new ErrorCode(value.code, value.name());
    }

    public static ErrorCode fromCode(int code) {
        return Arrays.stream(ProtocolError.values())
                .filter(value -> value.code == code)
                .findFirst()
                .map(value -> new ErrorCode(value.code, value.name()))
                .orElse(INTERNAL);
    }
}
