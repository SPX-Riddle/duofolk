package com.duofolk.common.web;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.InternalSignature;
import com.duofolk.common.observability.LogContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Clock;

public final class IdentityInterceptor implements HandlerInterceptor {
    public static final String ATTRIBUTE = CurrentIdentity.class.getName();
    private final String secret;
    private final String previousSecret;
    private final Clock clock;

    public IdentityInterceptor(String secret, String previousSecret, Clock clock) {
        this.secret = secret;
        this.previousSecret = previousSecret == null || previousSecret.isBlank() ? null : previousSecret;
        this.clock = clock;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.equals("/internal") || path.startsWith("/internal/")) {
            verifyCaller(request);
            return true;
        }
        String header = request.getHeader(IdentityHeaders.IDENTITY);
        String signature = request.getHeader(IdentityHeaders.SIGNATURE);
        if (header == null && signature == null) {
            if (method.hasMethodAnnotation(PublicEndpoint.class)
                    || method.getBeanType().isAnnotationPresent(PublicEndpoint.class)) {
                return true;
            }
            throw new ApiException(ErrorCode.AUTH_REQUIRED, "Authenticated identity is required");
        }
        try {
            if (header == null || signature == null) {
                throw new SecurityException("Incomplete identity");
            }
            var identity = IdentitySigner.verify(header, signature, secret, previousSecret, clock);
            request.setAttribute(ATTRIBUTE, identity);
            request.setAttribute(ATTRIBUTE + ".previousUid", MDC.get("uid"));
            MDC.put("uid", identity.subjectId());
            request.setAttribute(ATTRIBUTE + ".logScope", LogContext.open(LogContext.traceId(), identity.subjectId()));
            return true;
        } catch (SecurityException | IllegalArgumentException invalid) {
            LoggerFactory.getLogger(getClass()).warn("Rejected invalid identity signature");
            throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Invalid identity signature");
        }
    }

    @Override
    public void afterCompletion(
            HttpServletRequest request, HttpServletResponse response, Object handler, Exception failure) {
        var scope = (LogContext) request.getAttribute(ATTRIBUTE + ".logScope");
        if (scope != null) {
            scope.close();
        }
        String previous = (String) request.getAttribute(ATTRIBUTE + ".previousUid");
        if (previous == null) {
            MDC.remove("uid");
        } else {
            MDC.put("uid", previous);
        }
    }

    private void verifyCaller(HttpServletRequest request) {
        try {
            String caller = request.getHeader(IdentityHeaders.INTERNAL_CALLER);
            long expires = Long.parseLong(request.getHeader("X-Internal-Expires"));
            if (caller == null
                    || caller.isBlank()
                    || !InternalSignature.verify(
                            caller,
                            expires,
                            request.getHeader("X-Internal-Signature"),
                            secret,
                            previousSecret,
                            clock)) {
                throw new SecurityException("Invalid caller");
            }
        } catch (SecurityException | IllegalArgumentException invalid) {
            throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Signed internal caller is required");
        }
    }
}
