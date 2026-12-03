package com.duofolk.admin;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.IsolatedApplication;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.common.web.IdentityHeaders;
import com.duofolk.common.web.IdentitySigner;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminHttpIT {
    private static final String SECRET = "admin-http-internal-test-secret-012345";
    private final JsonMapper json = JacksonDefaults.mapper();
    private final List<Object> captures = new ArrayList<>();

    @Test
    void administratorHttpContractsAndCookiesWorkAtRootAndPrefix() throws Exception {
        DockerRequirement.check();
        for (String prefix : List.of("", "/nested/chat")) {
            verify(prefix);
        }
    }

    private void verify(String prefix) throws Exception {
        try (var mysql = IntegrationContainers.mysql()
                        .withDatabaseName(prefix.isEmpty() ? "admin_http_root" : "admin_http_prefix");
                var redis = IntegrationContainers.valkey()) {
            mysql.start();
            redis.start();
            TestSchema.apply(mysql, "admin");
            try (var app = IsolatedApplication.run(
                            new Class<?>[] {AdminApplication.class},
                            "--server.port=0",
                            "--management.server.port=0",
                            "--BASE_PATH=" + prefix,
                            "--duofolk.base-path=" + prefix,
                            "--server.servlet.context-path=" + prefix,
                            "--INTERNAL_SECRET=" + SECRET,
                            "--PUBLIC_BASE_URL=https://example.org" + prefix,
                            "--spring.datasource.url=" + mysql.getJdbcUrl(),
                            "--spring.datasource.username=" + mysql.getUsername(),
                            "--spring.datasource.password=" + mysql.getPassword(),
                            "--REDIS_URL=redis://" + redis.getHost() + ":" + redis.getMappedPort(6379));
                    var client = HttpClient.newHttpClient()) {
                String base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + prefix;
                var body = Map.of("username", "admin", "password", "change-me-admin-password");
                var login = call(client, base, "POST", "/auth/login", body, null);
                capture("login", body, login);
                var loginJson = json.readTree(login.body());
                assertEquals(200, loginJson.path("code").asInt(), login.body());
                String cookie = login.headers().firstValue("Set-Cookie").orElseThrow();
                assertTrue(cookie.contains("Path=" + prefix + "/api/admin/"), cookie);
                assertTrue(
                        cookie.contains("HttpOnly") && cookie.contains("Secure") && cookie.contains("SameSite=Strict"),
                        cookie);
                assertTrue(cookie.contains("Max-Age=43200"), cookie);
                String credential = cookie.substring("asid=".length(), cookie.indexOf(';'));
                var identity = new CurrentIdentity(
                        loginJson.at("/data/admin/id").asText(),
                        CurrentIdentity.SubjectType.ADMIN,
                        null,
                        CurrentIdentity.CredentialKind.ADMIN_SESSION,
                        AdminSessions.digest(credential),
                        Instant.now().plusSeconds(30));
                assertCode(call(client, base, "GET", "/admins", null, identity), 40002);
                var password =
                        Map.of("oldPassword", "change-me-admin-password", "newPassword", "my-changed-admin-password");
                var changed = call(client, base, "PUT", "/me/password", password, identity);
                capture("password", password, changed);
                assertCode(changed, 200);
                var me = call(client, base, "GET", "/me", null, identity);
                capture("me", Map.of(), me);
                assertFalse(
                        json.readTree(me.body()).at("/data/mustChangePassword").asBoolean());
                var create = Map.of("username", "operator", "role", "admin");
                var created = call(client, base, "POST", "/admins", create, identity);
                capture("create", create, created);
                assertCode(created, 200);
                String target =
                        json.readTree(created.body()).at("/data/admin/id").asText();
                var list = call(client, base, "GET", "/admins", null, identity);
                capture("list", Map.of(), list);
                assertCode(list, 200);
                assertCode(
                        call(client, base, "GET", "/admins?limit=invalid", null, identity),
                        ProtocolError.INVALID_ARGUMENT.code);
                assertCode(
                        call(client, base, "PATCH", "/admins/not-a-number", Map.of("status", "disabled"), identity),
                        ProtocolError.INVALID_ARGUMENT.code);
                var update = call(client, base, "PATCH", "/admins/" + target, Map.of("status", "disabled"), identity);
                capture("update", Map.of("id", target, "status", "disabled"), update);
                assertCode(update, 200);
                var set = call(
                        client,
                        base,
                        "PUT",
                        "/admins/" + target + "/password",
                        Map.of("newPassword", "another-admin-password"),
                        identity);
                capture("set-password", Map.of("id", target, "newPassword", "another-admin-password"), set);
                assertCode(set, 200);
                var reset = call(client, base, "POST", "/admins/" + target + "/reset-password", Map.of(), identity);
                capture("reset-password", Map.of("id", target), reset);
                assertCode(reset, 200);
                var logout = call(client, base, "POST", "/auth/logout", Map.of(), identity);
                capture("logout", Map.of(), logout);
                assertCode(logout, 200);
                assertTrue(
                        logout.headers().firstValue("Set-Cookie").orElseThrow().contains("Max-Age=0"));
                assertCode(call(client, base, "GET", "/me", null, identity), 10001);
                assertCode(call(client, base, "GET", "/me", null, null), 10001);
                var hash = app.getBean(JdbcTemplate.class)
                        .queryForObject("SELECT password_hash FROM admin_account WHERE username='admin'", String.class);
                assertTrue(hash.startsWith("$argon2id$"));
            }
        }
    }

    private HttpResponse<String> call(
            HttpClient client, String base, String method, String path, Object body, CurrentIdentity identity)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + "/api/admin/v1" + path))
                .header("Content-Type", "application/json");
        if (identity != null) {
            String encoded = IdentitySigner.encode(identity);
            request.header(IdentityHeaders.IDENTITY, encoded)
                    .header(IdentityHeaders.SIGNATURE, IdentitySigner.sign(encoded, SECRET));
        }
        return client.send(
                request.method(
                                method,
                                body == null
                                        ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private void capture(String name, Object request, HttpResponse<String> response) {
        captures.add(Map.of(
                "schema",
                "http/v1/admin/" + name + ".schema.json",
                "request",
                request,
                "response",
                Map.of("status", response.statusCode(), "body", json.readTree(response.body()))));
    }

    private void assertCode(HttpResponse<String> response, int code) {
        assertEquals(code, json.readTree(response.body()).path("code").asInt(), response.body());
    }
}
