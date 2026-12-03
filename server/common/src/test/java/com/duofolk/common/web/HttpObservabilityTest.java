package com.duofolk.common.web;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.test.TestHttp;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpObservabilityTest {
    static final String SECRET = "test-secret-012345678901234567890123";
    // The common test classpath carries the optional database client; this web-only service has no database.
    @SpringBootConfiguration
    @EnableAutoConfiguration(excludeName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
    @Import(Endpoints.class)
    static class App {}

    @RestController
    static class Endpoints {
        private final Environment environment;

        Endpoints(Environment environment) {
            this.environment = environment;
        }

        @PublicEndpoint
        @GetMapping("/api/relay")
        Object relay() {
            return new InternalServiceClient(
                            URI.create(environment.getRequiredProperty("downstream")),
                            "test",
                            SECRET,
                            Clock.systemUTC(),
                            TestHttp.TIMEOUTS)
                    .get("/internal/deny", Object.class);
        }

        @GetMapping("/internal/deny")
        Object deny() {
            throw new ApiException(ErrorCode.NOT_FRIENDS, "Not friends");
        }
    }

    private ConfigurableApplicationContext start(String... extra) {
        var args = new ArrayList<>(List.of(
                "--server.port=0",
                "--management.server.port=0",
                "--management.endpoints.web.exposure.include=health,prometheus",
                "--duofolk.internal-secret=" + SECRET,
                "--duofolk.display-time-zone=UTC",
                "--duofolk.max-text-code-points=16000",
                "--duofolk.max-file-bytes=20971520",
                "--duofolk.web-sync-interval-seconds=30",
                "--duofolk.internal-http.connect-timeout=1s",
                "--duofolk.internal-http.read-timeout=3s",
                "--logging.config=classpath:duofolk-logback.xml",
                "--spring.main.banner-mode=off"));
        args.addAll(List.of(extra));
        return SpringApplication.run(App.class, args.toArray(String[]::new));
    }

    @Test
    void twoServicesPreserveTraceAndExposeBusinessMetricsOnlyOnManagementPort() {
        try (var downstream = start();
                var upstream = start("--downstream=http://localhost:"
                        + downstream.getEnvironment().getProperty("local.server.port"))) {
            String base = "http://localhost:" + upstream.getEnvironment().getProperty("local.server.port");
            var client = RestClient.create(base);
            var response = client.get()
                    .uri("/api/relay")
                    .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
                    .retrieve()
                    .body(String.class);
            var json = JacksonDefaults.mapper().readTree(response);
            assertEquals(20013, json.get("code").asInt());
            assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", json.get("traceId").asString());
            String management =
                    "http://localhost:" + downstream.getEnvironment().getProperty("local.management.port");
            String metrics = RestClient.create(management)
                    .get()
                    .uri("/actuator/prometheus")
                    .retrieve()
                    .body(String.class);
            assertTrue(metrics.contains("code=\"20013\""));
            var denied = client.get()
                    .uri("/actuator/prometheus")
                    .exchange((request, result) -> result.getStatusCode().value());
            assertEquals(404, denied);
        }
    }
}
