package com.duofolk.common.web;

import com.duofolk.common.observability.LogContext;
import com.duofolk.common.observability.Traceparent;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Bounded buffering prevents unknown-length JSON bodies from bypassing the request limit. */
public class RequestContextFilter extends OncePerRequestFilter {
    private static final int MAX_JSON_BYTES = 1_048_576;
    private final Tracer tracer;
    private final List<RawRequestBody> rawBodies;

    public RequestContextFilter() {
        this(null);
    }

    public RequestContextFilter(Tracer tracer) {
        this(tracer, List.of());
    }

    public RequestContextFilter(Tracer tracer, List<RawRequestBody> rawBodies) {
        this.tracer = tracer;
        this.rawBodies = List.copyOf(rawBodies);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String parent = request.getHeader("traceparent");
        try {
            new Traceparent(parent);
        } catch (IllegalArgumentException invalid) {
            parent = "00-" + UUID.randomUUID().toString().replace("-", "") + "-"
                    + UUID.randomUUID().toString().replace("-", "").substring(0, 16) + "-01";
        }
        String traceId = parent.substring(3, 35);
        Span span = tracer == null
                ? null
                : tracer.spanBuilder()
                        .setParent(tracer.traceContextBuilder()
                                .traceId(traceId)
                                .spanId(parent.substring(36, 52))
                                .sampled(parent.endsWith("01"))
                                .build())
                        .name("http " + request.getMethod())
                        .start();
        String previousTrace = MDC.get("traceId");
        var scope = span == null ? null : tracer.withSpan(span);
        if (span != null) {
            parent = "00-" + span.context().traceId() + "-" + span.context().spanId() + "-01";
        }
        response.setHeader("traceparent", parent);
        MDC.put("traceId", traceId);
        try (var ignored = LogContext.open(traceId, null)) {
            String contentType = request.getContentType();
            HttpServletRequest incoming = request;
            if (rawBodies.stream().noneMatch(policy -> policy.matches(incoming))
                    && contentType != null
                    && (contentType.toLowerCase(Locale.ROOT).contains("/json")
                            || contentType.toLowerCase(Locale.ROOT).contains("+json"))) {
                if (request.getContentLengthLong() > MAX_JSON_BYTES) {
                    response.sendError(413);
                    return;
                }
                byte[] body = request.getInputStream().readNBytes(MAX_JSON_BYTES + 1);
                if (body.length > MAX_JSON_BYTES) {
                    response.sendError(413);
                    return;
                }
                request = new BufferedJsonRequest(request, body);
            }
            chain.doFilter(request, response);
        } finally {
            if (scope != null) {
                scope.close();
            }
            if (span != null) {
                span.end();
            }
            if (previousTrace == null) {
                MDC.remove("traceId");
            } else {
                MDC.put("traceId", previousTrace);
            }
        }
    }

    private static final class BufferedJsonRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        BufferedJsonRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            var input = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return input.read();
                }

                @Override
                public boolean isFinished() {
                    return input.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new IllegalStateException("JSON request uses synchronous MVC input");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
