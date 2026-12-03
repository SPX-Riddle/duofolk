package com.duofolk.admin;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.observability.LogContext;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Storage failures on administrator login and credential checks are authentication outages (HTTP 503). */
@RestControllerAdvice(basePackageClasses = AdminController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AdminExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(AdminExceptionHandler.class);

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<ApiResponse<Void>> unavailable(RuntimeException failure, HttpServletRequest request) {
        LOG.warn("Administrator storage unavailable", failure);
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean authentication = path.equals("/api/admin/v1/auth/login") || path.startsWith("/internal/v1/auth/");
        ErrorCode code = authentication ? ErrorCode.AUTH_SERVICE_UNAVAILABLE : ErrorCode.UNAVAILABLE;
        return ResponseEntity.status(authentication ? 503 : 200)
                .body(ApiResponse.failure(
                        code, "Administrator service is temporarily unavailable", null, LogContext.traceId()));
    }
}
