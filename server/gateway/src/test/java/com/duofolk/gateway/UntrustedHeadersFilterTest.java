package com.duofolk.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;

class UntrustedHeadersFilterTest {
    @Test
    void removesForgedHeadersBeforeRoutingAndBlocksInternalPaths() {
        var filter = new UntrustedHeadersFilter();
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/test")
                .header("X-Auth-Identity", "fake")
                .header("X-Auth-Signature", "fake")
                .header("X-Internal-Caller", "fake")
                .header("x-auth-owner", "fake")
                .header("X-Internal-Extra", "fake"));
        filter.filter(exchange, clean -> {
                    assertNull(clean.getRequest().getHeaders().getFirst("X-Auth-Identity"));
                    assertNull(clean.getRequest().getHeaders().getFirst("X-Internal-Caller"));
                    assertNull(clean.getRequest().getHeaders().getFirst("x-auth-owner"));
                    assertNull(clean.getRequest().getHeaders().getFirst("X-Internal-Extra"));
                    return Mono.empty();
                })
                .block();
        var internal = MockServerWebExchange.from(MockServerHttpRequest.get("/internal/test"));
        filter.filter(internal, ignored -> {
                    fail("Internal routes must not reach the route chain");
                    return Mono.empty();
                })
                .block();
        assertEquals(404, internal.getResponse().getStatusCode().value());
    }
}
