package com.duofolk.common.web;

import com.duofolk.common.core.ErrorCode;

public final class HttpErrorStatus {
    private HttpErrorStatus() {}

    public static int forError(ErrorCode error) {
        if (error.code() == 10001 || error.code() == 10003) {
            return 401;
        }
        if (error.code() == 10002) {
            return 503;
        }
        return 200;
    }
}
