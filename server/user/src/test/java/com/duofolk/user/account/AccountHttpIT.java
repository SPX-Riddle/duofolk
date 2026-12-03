package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.UtcTimestamp;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.IsolatedApplication;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.common.web.IdentitySigner;
import com.duofolk.user.UserApplication;
import com.duofolk.user.api.AuthenticatedSubject;
import com.duofolk.user.api.AuthenticationRequest;
import com.duofolk.user.auth.CredentialAuthentication;
import com.duofolk.user.auth.EmailCodeService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountHttpIT {
    private static final String SECRET = "account-http-test-signing-secret-0123456789";
    private final JsonMapper json = JacksonDefaults.mapper();
    private final List<Object> captures = new ArrayList<>();

    @Test
    void realAccountHttpEndpointsUsePublishedContractsAtANestedPrefix() throws Exception {
        DockerRequirement.check();
        try (var mysql = IntegrationContainers.mysql().withDatabaseName("account_http");
                var redis = IntegrationContainers.valkey()) {
            mysql.start();
            redis.start();
            TestSchema.apply(mysql, "user");
            try (var app = IsolatedApplication.run(
                            new Class<?>[] {UserApplication.class, AvatarTestStorage.class},
                            "--REGISTRATION_MODE=open",
                            "--server.port=0",
                            "--management.server.port=0",
                            "--spring.datasource.url=" + mysql.getJdbcUrl(),
                            "--spring.datasource.username=" + mysql.getUsername(),
                            "--spring.datasource.password=" + mysql.getPassword(),
                            "--duofolk.internal-secret=" + SECRET,
                            "--duofolk.public-base-url=https://example.org",
                            "--duofolk.base-path=/nested/chat",
                            "--server.servlet.context-path=/nested/chat",
                            "--REDIS_URL=redis://" + redis.getHost() + ":" + redis.getMappedPort(6379));
                    var client = HttpClient.newHttpClient()) {
                String base =
                        "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + "/nested/chat";
                var health = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                                        + app.getEnvironment().getProperty("local.management.port")
                                        + "/actuator/health"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, health.statusCode());
                assertTrue(
                        json.readTree(health.body())
                                .at("/components/mailMode/details/development")
                                .asBoolean(),
                        health.body());
                var codes = app.getBean(EmailCodeService.class);
                String email = "http@example.org";
                String code = codes.issue(email, "register", Instant.now());
                var registration =
                        Map.of("email", email, "code", code, "password", "password123", "nickname", "Http Owner");
                var registered = call(client, base, "POST", "/api/v1/auth/register", registration, null, null);
                capture("auth/register", registration, registered);
                assertEquals(200, registered.statusCode());
                String cookie = registered.headers().firstValue("set-cookie").orElseThrow();
                assertTrue(cookie.contains("Path=/nested/chat"));
                assertTrue(cookie.contains("Secure"));
                String sid = cookie.substring(4, cookie.indexOf(';'));
                var credential = new AuthenticationRequest("humanSession", sid);
                var subject = app.getBean(CredentialAuthentication.class).authenticate(credential);
                var me = call(client, base, "GET", "/api/v1/me", null, subject, sid);
                capture("auth/me", Map.of(), me);
                assertEquals(
                        "Http Owner",
                        json.readTree(me.body()).at("/data/nickname").asText());
                var issued = call(client, base, "POST", "/api/v1/agents/onboarding-codes", Map.of(), subject, sid);
                capture("agents/onboarding-codes", Map.of(), issued);
                var issuedData = json.readTree(issued.body()).get("data");
                String onboardingCode = issuedData.get("code").asText();
                String operation = issuedData.get("operationId").asText();
                assertTrue(
                        issuedData.get("instruction").asText().contains("https://example.org/nested/chat/connect.md"));
                var onboardBody = Map.of(
                        "code",
                        onboardingCode,
                        "installId",
                        "http-install",
                        "runtime",
                        "codex",
                        "connector",
                        Map.of("version", "1.0", "os", "darwin", "arch", "arm64"));
                var onboard = call(client, base, "POST", "/api/v1/agents/onboard", onboardBody, null, null);
                capture("agents/onboard", onboardBody, onboard);
                var onboardData = json.readTree(onboard.body()).get("data");
                assertNotNull(onboardData, onboard.body());
                String token = onboardData.get("credential").asText();
                String agentId = onboardData.at("/agent/id").asText();
                var listed = call(client, base, "GET", "/api/v1/agents", null, subject, sid);
                capture("agents/list", Map.of(), listed);
                assertFalse(listed.body().contains(token));
                var checked = call(
                        client, base, "GET", "/api/v1/agents/onboarding-operations/" + operation, null, subject, sid);
                capture("agents/onboarding-operations", Map.of("operationId", operation), checked);
                assertFalse(checked.body().contains(token));
                assertEquals(
                        agentId,
                        json.readTree(checked.body()).at("/data/agentId").asText());
                var ticket = call(client, base, "POST", "/api/v1/ws-tickets", Map.of("channel", "web"), subject, sid);
                capture("connection/ws-tickets", Map.of("channel", "web"), ticket);
                assertTrue(json.readTree(ticket.body())
                        .at("/data/url")
                        .asText()
                        .startsWith("wss://example.org/nested/chat/ws/web/v1?ticket=dft_"));
                var agentSubject = app.getBean(CredentialAuthentication.class)
                        .authenticate(new AuthenticationRequest("agentToken", token));
                var agentMe = call(client, base, "GET", "/api/v1/me", null, agentSubject, null);
                capture("auth/me", Map.of(), agentMe);
                assertEquals(
                        subject.subjectId(),
                        json.readTree(agentMe.body()).at("/data/owner/id").asText());
                var forbidden =
                        call(client, base, "POST", "/api/v1/agents/onboarding-codes", Map.of(), agentSubject, null);
                assertEquals(
                        ProtocolError.CREDENTIAL_NOT_ALLOWED.code,
                        json.readTree(forbidden.body()).get("code").asInt());
                var edited = call(
                        client,
                        base,
                        "PATCH",
                        "/api/v1/me",
                        Map.of("nickname", "Updated Owner", "bio", "Hello", "language", "en"),
                        subject,
                        sid);
                capture("account/profile", Map.of("nickname", "Updated Owner"), edited);
                String ownId = json.readTree(me.body()).at("/data/id").asText();
                var byId = call(client, base, "GET", "/api/v1/users/" + ownId, null, subject, sid);
                assertTrue(Long.parseLong(ownId) >= 10_000, "accounts receive sequential user IDs");
                capture("users/get", Map.of("id", ownId), byId);
                String peerEmail = "peer@example.org";
                String peerCode = codes.issue(peerEmail, "register", Instant.now());
                var peerResponse = call(
                        client,
                        base,
                        "POST",
                        "/api/v1/auth/register",
                        Map.of("email", peerEmail, "code", peerCode, "password", "password123", "nickname", "Peer"),
                        null,
                        null);
                String peerCookie =
                        peerResponse.headers().firstValue("set-cookie").orElseThrow();
                String peerSid = peerCookie.substring(4, peerCookie.indexOf(';'));
                var peer = app.getBean(CredentialAuthentication.class)
                        .authenticate(new AuthenticationRequest("humanSession", peerSid));
                var friendBody = Map.of("targetId", peer.subjectId(), "message", "Hello", "remark", "Private remark");
                var created = call(client, base, "POST", "/api/v1/friend-requests", friendBody, subject, sid);
                capture("friend-requests/create", friendBody, created);
                String requestId = json.readTree(created.body()).at("/data/id").asText();
                var received = call(
                        client,
                        base,
                        "GET",
                        "/api/v1/friend-requests?box=incoming&status=pending",
                        null,
                        peer,
                        peerSid);
                capture("friend-requests/list", Map.of("box", "incoming", "status", "pending"), received);
                assertFalse(received.body().contains("Private remark"));
                var accepted = call(
                        client,
                        base,
                        "POST",
                        "/api/v1/friend-requests/" + requestId + "/accept",
                        Map.of("remark", "Receiver remark"),
                        peer,
                        peerSid);
                capture("friend-requests/accept", Map.of("id", requestId, "remark", "Receiver remark"), accepted);
                var friends = call(client, base, "GET", "/api/v1/friends", null, subject, sid);
                capture("friends/list", Map.of(), friends);
                assertTrue(friends.body().contains("Private remark"));
                assertTrue(call(client, base, "GET", "/api/v1/friends", null, peer, peerSid)
                        .body()
                        .contains("Receiver remark"));
                var managedRequest = call(
                        client, base, "POST", "/api/v1/friend-requests", Map.of("targetId", agentId), peer, peerSid);
                String managedId =
                        json.readTree(managedRequest.body()).at("/data/id").asText();
                var managedAccept = call(
                        client,
                        base,
                        "POST",
                        "/api/v1/agents/" + agentId + "/friend-requests/" + managedId + "/accept",
                        Map.of(),
                        subject,
                        sid);
                assertEquals(
                        200, json.readTree(managedAccept.body()).get("code").asInt());
                String managedPath = "/api/v1/agents/" + agentId + "/friends";
                var managedList = call(client, base, "GET", managedPath, null, subject, sid);
                capture("agents/friends-list", Map.of("agentId", agentId), managedList);
                assertTrue(managedList.body().contains(peer.subjectId()));
                var deniedManaged = call(client, base, "GET", managedPath, null, peer, peerSid);
                assertEquals(
                        ProtocolError.NOT_AGENT_OWNER.code,
                        json.readTree(deniedManaged.body()).get("code").asInt());
                var tokenManaged = call(client, base, "GET", managedPath, null, agentSubject, null);
                assertEquals(
                        ProtocolError.CREDENTIAL_NOT_ALLOWED.code,
                        json.readTree(tokenManaged.body()).get("code").asInt());
                var managedRemark = call(
                        client,
                        base,
                        "PATCH",
                        managedPath + "/" + peer.subjectId(),
                        Map.of("remark", "Managed remark"),
                        subject,
                        sid);
                capture(
                        "agents/friends-remark",
                        Map.of("agentId", agentId, "userId", peer.subjectId(), "remark", "Managed remark"),
                        managedRemark);
                assertEquals(
                        200, json.readTree(managedRemark.body()).get("code").asInt());
                assertTrue(call(client, base, "GET", managedPath, null, subject, sid)
                        .body()
                        .contains("Managed remark"));
                var managedDelete =
                        call(client, base, "DELETE", managedPath + "/" + peer.subjectId(), null, subject, sid);
                capture("agents/friends-delete", Map.of("agentId", agentId, "userId", peer.subjectId()), managedDelete);
                assertEquals(
                        200, json.readTree(managedDelete.body()).get("code").asInt());
                assertFalse(call(client, base, "GET", managedPath, null, subject, sid)
                        .body()
                        .contains(peer.subjectId()));
                var passwordChange = call(
                        client,
                        base,
                        "POST",
                        "/api/v1/me/password",
                        Map.of("oldPassword", "password123", "newPassword", "changed-password"),
                        subject,
                        sid);
                capture(
                        "account/password",
                        Map.of("oldPassword", "password123", "newPassword", "changed-password"),
                        passwordChange);
                var removed = call(client, base, "DELETE", "/api/v1/friends/" + peer.subjectId(), null, subject, sid);
                capture("friends/delete", Map.of("userId", peer.subjectId()), removed);
                var avatar = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
                var png = new ByteArrayOutputStream();
                ImageIO.write(avatar, "png", png);
                // Binary storage is independently exercised against SeaweedFS; HTTP uses a deterministic test store.
                var invalidAvatar =
                        call(client, base, "PUT", "/api/v1/me/avatar", Map.of("invalid", true), subject, sid);
                assertEquals(
                        ProtocolError.INVALID_ARGUMENT.code,
                        json.readTree(invalidAvatar.body()).get("code").asInt());
                var uploaded =
                        avatar(client, base, "/api/v1/agents/" + agentId + "/avatar", subject, png.toByteArray());
                capture(
                        "agents/avatar",
                        Map.of("agentId", agentId, "contentType", "image/png", "size", png.size()),
                        uploaded);
                String avatarUrl =
                        json.readTree(uploaded.body()).at("/data/avatarUrl").asText();
                var publicImage = client.send(
                        HttpRequest.newBuilder(URI.create(
                                        base + "/files/avatars/" + avatarUrl.substring(avatarUrl.lastIndexOf('/') + 1)))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, publicImage.statusCode());
                assertEquals(
                        "image/png",
                        publicImage.headers().firstValue("content-type").orElseThrow());
                assertTrue(avatarUrl.endsWith(".png"), avatarUrl);
                assertArrayEquals(png.toByteArray(), publicImage.body(), "Avatars are served exactly as uploaded");
                var deniedAvatar =
                        avatar(client, base, "/api/v1/agents/" + agentId + "/avatar", peer, png.toByteArray());
                assertEquals(
                        ProtocolError.NOT_AGENT_OWNER.code,
                        json.readTree(deniedAvatar.body()).get("code").asInt());
                String uninstallId = UUID.randomUUID().toString();
                String createdAt = UtcTimestamp.format(Instant.now());
                var deactivation = call(
                        client,
                        base,
                        "DELETE",
                        "/api/v1/agents/" + agentId,
                        Map.of("operationId", uninstallId, "requestCreatedAt", createdAt),
                        subject,
                        sid);
                capture(
                        "agents/deactivate",
                        Map.of("agentId", agentId, "operationId", uninstallId, "requestCreatedAt", createdAt),
                        deactivation);
                assertEquals(
                        "pending",
                        json.readTree(deactivation.body()).at("/data/status").asText());
                var progress = call(
                        client,
                        base,
                        "GET",
                        "/api/v1/agents/" + agentId + "/operations/" + uninstallId,
                        null,
                        subject,
                        sid);
                capture("agents/operations", Map.of("agentId", agentId, "operationId", uninstallId), progress);
                var loggedOut = call(client, base, "POST", "/api/v1/auth/logout", Map.of(), subject, sid);
                capture("auth/logout", Map.of(), loggedOut);
                assertThrows(
                        ApiException.class,
                        () -> app.getBean(CredentialAuthentication.class).authenticate(credential));
                var tasks = app.getBean(JdbcTemplate.class);
                assertEquals(
                        2,
                        tasks.queryForObject(
                                "SELECT COUNT(*) FROM outbox_event WHERE event_type='SessionRevoked'", Integer.class));
            }
        }
    }

    static class AvatarTestStorage {
        @Bean
        @Primary
        AvatarStore testAvatarStore() {
            var objects = new ConcurrentHashMap<String, byte[]>();
            return new AvatarStore() {
                public void put(String key, byte[] bytes) {
                    objects.put(key, bytes.clone());
                }

                public byte[] get(String key) {
                    return objects.get(key);
                }

                public void delete(String key) {
                    objects.remove(key);
                }
            };
        }
    }

    private HttpResponse<String> avatar(
            HttpClient client, String base, String path, AuthenticatedSubject subject, byte[] bytes) throws Exception {
        var identity = new CurrentIdentity(
                subject.subjectId(),
                CurrentIdentity.SubjectType.HUMAN,
                null,
                CurrentIdentity.CredentialKind.HUMAN_SESSION,
                subject.credentialId(),
                Instant.now().plusSeconds(30));
        String encoded = IdentitySigner.encode(identity);
        return client.send(
                HttpRequest.newBuilder(URI.create(base + path))
                        .header("Content-Type", "image/png")
                        .header("X-Auth-Identity", encoded)
                        .header("X-Auth-Signature", IdentitySigner.sign(encoded, SECRET))
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> call(
            HttpClient client,
            String base,
            String method,
            String path,
            Object body,
            AuthenticatedSubject subject,
            String sid)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json");
        if (subject != null) {
            var identity = new CurrentIdentity(
                    subject.subjectId(),
                    "agent".equals(subject.subjectType())
                            ? CurrentIdentity.SubjectType.AGENT
                            : CurrentIdentity.SubjectType.HUMAN,
                    subject.ownerId(),
                    "agent".equals(subject.subjectType())
                            ? CurrentIdentity.CredentialKind.AGENT_TOKEN
                            : CurrentIdentity.CredentialKind.HUMAN_SESSION,
                    subject.credentialId(),
                    Instant.now().plusSeconds(30),
                    subject.sessionGeneration(),
                    subject.statusVersion());
            String encoded = IdentitySigner.encode(identity);
            request.header("X-Auth-Identity", encoded).header("X-Auth-Signature", IdentitySigner.sign(encoded, SECRET));
        }
        if (sid != null) {
            request.header("Cookie", "sid=" + sid);
        }
        request.method(
                method,
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return response;
    }

    private void capture(String schema, Object request, HttpResponse<String> response) {
        assertEquals(200, json.readTree(response.body()).get("code").asInt(), response.body());
        captures.add(Map.of(
                "schema",
                "http/v1/" + schema + ".schema.json",
                "request",
                request,
                "response",
                Map.of("status", response.statusCode(), "body", json.readTree(response.body()))));
    }
}
