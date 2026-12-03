package com.duofolk.common.core;

import java.util.Objects;

/** A business failure that can be rendered consistently by every HTTP adapter. */
public final class ApiException extends RuntimeException {
    private final ErrorCode error;
    private final Object data;

    public ApiException(ErrorCode error, String message) {
        this(error, message, null);
    }

    public ApiException(ErrorCode error, String message, Object data) {
        super(Objects.requireNonNullElse(message, error.name()));
        this.error = Objects.requireNonNull(error);
        this.data = data;
    }

    public ErrorCode error() {
        return error;
    }

    public Object data() {
        return data;
    }
}
