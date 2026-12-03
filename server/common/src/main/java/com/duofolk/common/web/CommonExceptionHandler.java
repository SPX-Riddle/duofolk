package com.duofolk.common.web;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Turns exceptions into the protocol envelope for every servlet service. A service adds its own advice, with a
 * higher precedence, only for a case that differs.
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class CommonExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(CommonExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiResponse<?>> business(ApiException error) {
        LOG.info(
                "Business request rejected code={} error={}",
                error.error().code(),
                error.error().name());
        return ResponseEntity.status(HttpErrorStatus.forError(error.error())).body(ErrorResponseFactory.from(error));
    }

    /** Malformed or invalid input, including Bean Validation failures of {@code @Valid} request bodies. */
    @ExceptionHandler({
        IllegalArgumentException.class,
        HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class,
        MissingServletRequestParameterException.class,
        MethodArgumentNotValidException.class,
        HandlerMethodValidationException.class
    })
    public ResponseEntity<ApiResponse<?>> invalid(Exception error) {
        // A client error: the response carries the code, the log only helps when debugging a client.
        LOG.debug("Request rejected as invalid", error);
        return ResponseEntity.ok(ApiResponse.failure(
                ErrorCode.INVALID_ARGUMENT, "Request validation failed", null, LogContext.traceId()));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<ApiResponse<?>> unavailable(RuntimeException error) {
        LOG.warn("Storage unavailable", error);
        return ResponseEntity.status(HttpErrorStatus.forError(ErrorCode.UNAVAILABLE))
                .body(ApiResponse.failure(
                        ErrorCode.UNAVAILABLE, "Storage is temporarily unavailable", null, LogContext.traceId()));
    }
}
