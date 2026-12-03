package com.duofolk.common.web;

import com.duofolk.common.core.InternalSignature;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Retries only explicitly declared idempotent reads, never a timed-out write. */
public final class InternalServiceClient {
    private static final Logger LOG = LoggerFactory.getLogger(InternalServiceClient.class);
    private final RestClient client;

    public InternalServiceClient(URI baseUrl, String caller, String secret, Clock clock, InternalHttpProperties http) {
        this(RestClient.builder()
                .baseUrl(baseUrl.toString())
                .configureMessageConverters(converters ->
                        converters.withJsonConverter(new JacksonJsonHttpMessageConverter(JacksonDefaults.mapper())))
                .requestFactory(requestFactory(http))
                .requestInterceptor((request, body, execution) -> {
                    long expires = Instant.now(clock).plusSeconds(30).getEpochSecond();
                    request.getHeaders().set(IdentityHeaders.INTERNAL_CALLER, caller);
                    request.getHeaders().set("X-Internal-Expires", Long.toString(expires));
                    request.getHeaders().set("X-Internal-Signature", InternalSignature.sign(caller, expires, secret));
                    String traceId = LogContext.traceId();
                    if (traceId != null) {
                        request.getHeaders()
                                .set(
                                        "traceparent",
                                        "00-" + traceId + "-"
                                                + UUID.randomUUID()
                                                        .toString()
                                                        .replace("-", "")
                                                        .substring(0, 16) + "-01");
                    }
                    return execution.execute(request, body);
                })
                .build());
    }

    InternalServiceClient(RestClient client) {
        this.client = client;
    }

    public <T> T get(String path, Class<T> type) {
        return get(path, ParameterizedTypeReference.forType(type));
    }

    /** URI-template values are encoded once, including '+' in email addresses and opaque cursors. */
    public <T> T get(String path, Map<String, ?> variables, Class<T> type) {
        try {
            return client.get().uri(path, variables).retrieve().body(type);
        } catch (ResourceAccessException retryable) {
            LOG.warn("Internal read {} failed; retrying once", path, retryable);
            return client.get().uri(path, variables).retrieve().body(type);
        }
    }

    public <T> T get(String path, ParameterizedTypeReference<T> type) {
        try {
            return client.get().uri(path).retrieve().body(type);
        } catch (ResourceAccessException retryable) {
            LOG.warn("Internal read {} failed; retrying once", path, retryable);
            return client.get().uri(path).retrieve().body(type);
        }
    }

    public <T> T post(String path, Object body, Class<T> type) {
        return post(path, body, ParameterizedTypeReference.forType(type));
    }

    public <T> T post(String path, Object body, ParameterizedTypeReference<T> type) {
        return client.post().uri(path).body(body).retrieve().body(type);
    }

    private static JdkClientHttpRequestFactory requestFactory(InternalHttpProperties http) {
        var factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(http.connectTimeout()).build());
        factory.setReadTimeout(http.readTimeout());
        return factory;
    }
}
