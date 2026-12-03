package com.duofolk.common.web;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.observability.LogContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CommonWebTest {
    private static final Instant NOW = Instant.parse("2026-11-01T00:00:00Z");
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Endpoints())
            .setControllerAdvice(new CommonExceptionHandler())
            .addInterceptors(
                    new IdentityInterceptor("current-test-key", "previous-test-key", Clock.fixed(NOW, ZoneOffset.UTC)))
            .addFilters(new RequestContextFilter())
            .build();

    @Test
    void rejectsMissingAndForgedIdentityButAllowsExplicitPublicEndpoint() throws Exception {
        mvc.perform(get("/private")).andExpect(status().isUnauthorized());
        mvc.perform(get("/private")
                        .header(IdentityHeaders.IDENTITY, "forged")
                        .header(IdentityHeaders.SIGNATURE, "invalid"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/public")).andExpect(status().isOk());
        mvc.perform(get("/internal/v1/example")).andExpect(status().isUnauthorized());
    }

    @Test
    void signedRequestKeepsBusinessCodeAndAuthenticationOutageStatus() throws Exception {
        String identity = IdentitySigner.encode(new CurrentIdentity(
                "901",
                CurrentIdentity.SubjectType.HUMAN,
                null,
                CurrentIdentity.CredentialKind.HUMAN_SESSION,
                "session-test",
                NOW.plusSeconds(30)));
        var result = mvc.perform(get("/private")
                        .header(IdentityHeaders.IDENTITY, identity)
                        .header(IdentityHeaders.SIGNATURE, IdentitySigner.sign(identity, "previous-test-key")))
                .andExpect(status().isOk())
                .andReturn();
        assertCode(result.getResponse().getContentAsString(), 20013);
        mvc.perform(get("/outage")).andExpect(status().isServiceUnavailable());
    }

    @Test
    void beanValidationAndStorageFailuresUseTheProtocolCodes() throws Exception {
        var invalid = mvc.perform(
                        post("/validated").contentType("application/json").content("{\"name\":\" \"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertCode(invalid.getResponse().getContentAsString(), ErrorCode.INVALID_ARGUMENT.code());
        var valid = mvc.perform(
                        post("/validated").contentType("application/json").content("{\"name\":\"ok\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertCode(valid.getResponse().getContentAsString(), 200);
        var storage = mvc.perform(get("/storage")).andExpect(status().isOk()).andReturn();
        assertCode(storage.getResponse().getContentAsString(), ErrorCode.UNAVAILABLE.code());
    }

    @Test
    void forwardedTraceRemainsStableAndLargeJsonIsRejected() throws Exception {
        String trace = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        mvc.perform(get("/public").header("traceparent", trace)).andExpect(header().string("traceparent", trace));
        mvc.perform(post("/public").contentType("application/json").content("x".repeat(1_048_577)))
                .andExpect(status().isPayloadTooLarge());
    }

    private void assertCode(String body, int code) {
        Assertions.assertEquals(
                code, JacksonDefaults.mapper().readTree(body).get("code").asInt());
    }

    @Test
    void missingContentLengthCannotBypassTheJsonLimit() throws Exception {
        var request = new MockHttpServletRequest() {
            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        request.setContentType("application/json");
        request.setContent(new byte[1_048_577]);
        var response = new MockHttpServletResponse();
        new RequestContextFilter()
                .doFilter(request, response, (req, res) -> Assertions.fail("Oversized JSON reached the application"));
        Assertions.assertEquals(413, response.getStatus());
    }

    @RestController
    static class Endpoints {
        record Named(@NotBlank String name) {}

        @PublicEndpoint
        @PostMapping("/validated")
        Object validated(@Valid @RequestBody Named body) {
            return ApiResponse.success(body.name(), "test-trace");
        }

        @PublicEndpoint
        @GetMapping("/storage")
        Object storage() {
            throw new QueryTimeoutException("database timed out");
        }

        @GetMapping("/private")
        Object privateEndpoint() {
            Assertions.assertEquals("901", LogContext.uid());
            Assertions.assertEquals("901", MDC.get("uid"));
            throw new ApiException(ErrorCode.NOT_FRIENDS, "Not friends");
        }

        @PublicEndpoint
        @GetMapping("/public")
        ApiResponse<?> publicEndpoint() {
            return ApiResponse.success(null, "test-trace");
        }

        @PublicEndpoint
        @GetMapping("/outage")
        Object outage() {
            throw new ApiException(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "Authentication temporarily unavailable");
        }

        @PublicEndpoint
        @GetMapping("/internal/v1/example")
        Object internal() {
            return ApiResponse.success(null, "test-trace");
        }
    }
}
