package com.duofolk.gateway;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.InternalSignature;
import com.duofolk.common.core.JacksonDefaults;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;

public class AuthenticationClient {
    private final WebClient client;
    private final URI endpoint;
    private final URI adminEndpoint;
    private final String secret;
    private final Duration timeout;

    public AuthenticationClient(
            WebClient client, URI userUrl, URI adminUrl, String basePath, String secret, Duration timeout) {
        this.client = client;
        this.timeout = timeout;
        String prefix = basePath == null || basePath.isBlank() || "/".equals(basePath) ? "" : basePath;
        this.endpoint = userUrl.resolve(prefix + "/internal/v1/auth/authenticate");
        this.adminEndpoint = adminUrl == null ? null : adminUrl.resolve(prefix + "/internal/v1/auth/authenticate");
        this.secret = secret;
    }

    public Mono<AuthenticatedSubject> authenticate(AuthenticationRequest request, String traceparent) {
        return Mono.defer(() -> {
                    URI target = "adminSession".equals(request.kind()) ? adminEndpoint : endpoint;
                    if (target == null) {
                        return Mono.error(unavailable());
                    }
                    long expires = Instant.now().plusSeconds(30).getEpochSecond();
                    return client.post()
                            .uri(target)
                            .header("X-Internal-Caller", "gateway")
                            .header("X-Internal-Expires", Long.toString(expires))
                            .header("X-Internal-Signature", InternalSignature.sign("gateway", expires, secret))
                            .header("traceparent", traceparent)
                            .bodyValue(request)
                            .exchangeToMono(response -> {
                                if (response.statusCode().is5xxServerError()) {
                                    return response.releaseBody().then(Mono.error(unavailable()));
                                }
                                if (response.statusCode().value() != 200
                                        && response.statusCode().value() != 401) {
                                    return response.releaseBody().then(Mono.error(unavailable()));
                                }
                                return response.bodyToMono(new ParameterizedTypeReference<ApiResponse<JsonNode>>() {})
                                        .flatMap(body -> {
                                            if (body.code() != 200) {
                                                var error = ErrorCode.fromCode(body.code());
                                                if (!Set.of(
                                                                "AUTH_REQUIRED",
                                                                "CREDENTIAL_INVALID",
                                                                "ACCOUNT_BANNED",
                                                                "USER_DEACTIVATED",
                                                                "AUTH_SERVICE_UNAVAILABLE",
                                                                "RATE_LIMITED")
                                                        .contains(error.name())) {
                                                    return Mono.error(unavailable());
                                                }
                                                Object data = body.data() == null
                                                                || body.data().isNull()
                                                        ? null
                                                        : JacksonDefaults.mapper()
                                                                .convertValue(body.data(), Object.class);
                                                return Mono.error(
                                                        new ApiException(error, "Authentication rejected", data));
                                            }
                                            if (response.statusCode().value() != 200) {
                                                return Mono.error(unavailable());
                                            }
                                            if (body.data() == null
                                                    || body.data().isNull()) {
                                                return Mono.error(unavailable());
                                            }
                                            return Mono.just(JacksonDefaults.mapper()
                                                    .treeToValue(body.data(), AuthenticatedSubject.class));
                                        });
                            });
                })
                .timeout(timeout)
                .switchIfEmpty(Mono.error(unavailable()))
                .onErrorMap(error -> !(error instanceof ApiException), error -> unavailable());
    }

    private static ApiException unavailable() {
        return new ApiException(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "Authentication is temporarily unavailable");
    }
}
