package com.duofolk.gateway;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;

class AuthenticationClientTest {
    @Test
    void sharedHttpRateLimitKeepsItsRetryAdviceAndDoesNotBecomeAnAuthenticationOutage() {
        var client = new AuthenticationClient(
                WebClient.builder()
                        .exchangeFunction(request -> Mono.just(
                                response(HttpStatus.OK, "{\"code\":10006,\"data\":{\"retryAfterSeconds\":15}}")))
                        .build(),
                URI.create("http://example.org"),
                null,
                "",
                "test-secret",
                Duration.ofSeconds(3));
        var failure = assertThrows(
                ApiException.class,
                () -> client.authenticate(new AuthenticationRequest("humanSession", "test", true, true), "trace")
                        .block());
        assertEquals(ErrorCode.RATE_LIMITED, failure.error());
        assertEquals(15, ((Map<?, ?>) failure.data()).get("retryAfterSeconds"));
    }

    @Test
    void malformedAndUnavailableResponsesFailClosedWithoutRetries() {
        for (var response : List.of(
                ClientResponse.create(HttpStatus.OK).build(),
                response(HttpStatus.OK, "{}"),
                response(HttpStatus.OK, "{\"code\":200,\"data\":null}"),
                response(HttpStatus.OK, "{\"code\":99999}"),
                response(HttpStatus.OK, "not JSON"),
                response(HttpStatus.UNAUTHORIZED, "{\"code\":200,\"data\":{\"subjectId\":\"42\"}}"),
                response(HttpStatus.FORBIDDEN, "{\"code\":10003}"),
                response(HttpStatus.SERVICE_UNAVAILABLE, "{\"code\":10002}"))) {
            var calls = new AtomicInteger();
            var webClient = WebClient.builder()
                    .exchangeFunction(request -> {
                        calls.incrementAndGet();
                        return Mono.just(response);
                    })
                    .build();
            var client = new AuthenticationClient(
                    webClient, URI.create("http://example.org"), null, "", "test-secret", Duration.ofSeconds(3));
            var failure = assertThrows(
                    ApiException.class,
                    () -> client.authenticate(new AuthenticationRequest("agentToken", "dfa_test"), "trace")
                            .block());
            assertEquals(ErrorCode.AUTH_SERVICE_UNAVAILABLE, failure.error());
            assertEquals(1, calls.get());
        }
    }

    @Test
    void stalledAuthenticationHasABoundedTimeout() {
        var client = new AuthenticationClient(
                WebClient.builder().exchangeFunction(request -> Mono.never()).build(),
                URI.create("http://example.org"),
                null,
                "",
                "test-secret",
                Duration.ofSeconds(3));
        assertTimeout(Duration.ofSeconds(5), () -> {
            var failure = assertThrows(
                    ApiException.class,
                    () -> client.authenticate(new AuthenticationRequest("agentToken", "dfa_test"), "trace")
                            .block());
            assertEquals(ErrorCode.AUTH_SERVICE_UNAVAILABLE, failure.error());
        });
    }

    private static ClientResponse response(HttpStatus status, String body) {
        return ClientResponse.create(status)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .body(body)
                .build();
    }
}
