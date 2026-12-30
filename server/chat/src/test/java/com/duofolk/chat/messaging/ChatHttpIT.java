package com.duofolk.chat.messaging;

import com.duofolk.chat.ChatApplication;
import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.connection.WebSocketServer;
import com.duofolk.chat.delivery.DeliveryBridge;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.InternalSignature;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.UtcTimestamp;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.IsolatedApplication;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.common.web.IdentitySigner;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatHttpIT {
    static final String SECRET = "chat-http-secret-0123456789-0123456789";
    final JsonMapper json = JacksonDefaults.mapper();
    final List<Object> captures = new ArrayList<>();

    public static class Ports {
        @Bean
        @Primary
        ChatAccounts testAccounts() {
            var accounts = new ChatTestSupport.Accounts();
            accounts.add(1, "human", null);
            accounts.add(2, "human", null);
            accounts.add(3, "agent", 1L);
            accounts.friend(1, 2);
            accounts.friend(1, 3);
            return accounts;
        }
    }

    @Test
    void realHttpUsesPublishedContractsAndProxiedStorageAtBothBasePaths() throws Exception {
        verify("");
        verify("/nested/chat");
    }

    void verify(String prefix) throws Exception {
        DockerRequirement.check();
        try (var mysql = IntegrationContainers.mysql()
                        .withDatabaseName("chat_http")
                        .withUrlParam("connectionTimeZone", "UTC")
                        .withUrlParam("forceConnectionTimeZoneToSession", "true");
                var redis = IntegrationContainers.valkey();
                var s3 = IntegrationContainers.seaweedFs()
                        .withCopyToContainer(Transferable.of("""
                    {"identities":[{"name":"server",
                    "credentials":[{"accessKey":"attachment-test","secretKey":"attachment-secret"}],
                    "actions":["Admin","Read","Write","List"]}]}
                    """), "/etc/weed/s3.json")
                        .withCommand(
                                "server",
                                "-s3",
                                "-s3.config=/etc/weed/s3.json",
                                "-dir=/data",
                                "-volume.max=32",
                                "-master.volumeSizeLimitMB=64")) {
            mysql.start();
            redis.start();
            s3.start();
            // The web ticket below belongs to this session, as the user service would have stored it.
            try (var records = TestRedis.connect("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379))) {
                records.template().opsForHash().put("user:{1}", "guard", "generation");
                records.template()
                        .opsForHash()
                        .put(
                                "user:{1}",
                                "s:test",
                                "{\"userId\":\"1\",\"generation\":\"generation\",\"authorizationVersion\":1,"
                                        + "\"expiresAt\":" + Long.MAX_VALUE / 2 + "}");
            }
            TestSchema.apply(mysql, "chat");
            String endpoint = "http://" + s3.getHost() + ":" + s3.getMappedPort(8333);
            try (var admin = S3Client.builder()
                    .endpointOverride(URI.create(endpoint))
                    .region(Region.US_EAST_1)
                    .forcePathStyle(true)
                    .credentialsProvider(StaticCredentialsProvider.create(
                            AwsBasicCredentials.create("attachment-test", "attachment-secret")))
                    .build()) {
                admin.createBucket(b -> b.bucket("attachments"));
            }
            try (var ticketServer = new TicketServer();
                    var app = IsolatedApplication.run(
                            new Class<?>[] {ChatApplication.class, Ports.class},
                            "--server.port=0",
                            "--management.server.port=0",
                            "--spring.datasource.url=" + mysql.getJdbcUrl(),
                            "--spring.datasource.username=" + mysql.getUsername(),
                            "--spring.datasource.password=" + mysql.getPassword(),
                            "--INTERNAL_SECRET=" + SECRET,
                            "--PUBLIC_BASE_URL=https://example.org",
                            "--BASE_PATH=" + prefix,
                            "--USER_SERVICE_URL=http://127.0.0.1:"
                                    + ticketServer.server.getAddress().getPort(),
                            "--S3_ENDPOINT=" + endpoint,
                            "--S3_ACCESS_KEY=attachment-test",
                            "--S3_SECRET_KEY=attachment-secret",
                            "--REDIS_URL=redis://" + redis.getHost() + ":" + redis.getMappedPort(6379),
                            "--CHAT_WS_PORT=0",
                            "--duofolk.base-path=" + prefix,
                            "--server.servlet.context-path=" + prefix);
                    var proxy = proxy(Integer.parseInt(app.getEnvironment().getProperty("local.server.port")))) {
                String base = "http://" + proxy.getHost() + ":" + proxy.getMappedPort(80) + prefix;
                var warning = Map.of("operationId", "http-warning", "userId", "3", "text", "Review the Agent output.");
                var warned = internal(base, "POST", "/internal/v1/chat/warnings", warning, "admin");
                assertEquals(200, json.readTree(warned.body()).path("code").asInt(), warned.body());
                captures.add(Map.of(
                        "schema",
                        "internal/chat-warning.schema.json",
                        "request",
                        warning,
                        "response",
                        Map.of("status", warned.statusCode(), "body", json.readTree(warned.body()))));
                var status = internal(base, "GET", "/internal/v1/chat/warnings/http-warning", null, "admin");
                captures.add(Map.of(
                        "schema",
                        "internal/chat-warning-status.schema.json",
                        "request",
                        Map.of("operationId", "http-warning"),
                        "response",
                        Map.of("status", status.statusCode(), "body", json.readTree(status.body()))));
                assertEquals(
                        ProtocolError.FORBIDDEN.code,
                        json.readTree(internal(base, "POST", "/internal/v1/chat/warnings", warning, "user")
                                        .body())
                                .path("code")
                                .asInt());
                var created = call(
                        base,
                        "POST",
                        "/api/v1/groups",
                        Map.of("clientRequestId", "http-group", "name", "Group", "memberIds", List.of("2", "3")),
                        1);
                capture(
                        "groups/create",
                        Map.of("clientRequestId", "http-group", "name", "Group", "memberIds", List.of("2", "3")),
                        created);
                String conversation =
                        json.readTree(created.body()).at("/data/conversationId").asText();
                assertFalse(conversation.isBlank(), created.body());
                var content = Map.of(
                        "format",
                        "markdown",
                        "text",
                        "HTTP message",
                        "mentions",
                        List.of(),
                        "attachmentIds",
                        List.of());
                var request = Map.of(
                        "clientRequestId",
                        "http-send",
                        "requestCreatedAt",
                        UtcTimestamp.format(Instant.now()),
                        "content",
                        content);
                var sent = call(base, "POST", "/api/v1/conversations/" + conversation + "/messages", request, 3);
                assertEquals(200, json.readTree(sent.body()).path("code").asInt(), sent.body());
                var schemaRequest = new LinkedHashMap<String, Object>(request);
                schemaRequest.put("conversationId", conversation);
                capture("conversations/send-skill-message", schemaRequest, sent);
                var rejected = call(base, "POST", "/api/v1/conversations/" + conversation + "/messages", request, 1);
                assertEquals(10004, json.readTree(rejected.body()).path("code").asInt());
                capture("conversations/list", Map.of(), call(base, "GET", "/api/v1/conversations", null, 1));
                capture(
                        "conversations/messages",
                        Map.of("conversationId", conversation, "afterSeq", "0", "limit", 50),
                        call(base, "GET", "/api/v1/conversations/" + conversation + "/messages?afterSeq=0", null, 1));
                var detail = call(base, "GET", "/api/v1/conversations/" + conversation, null, 3);
                assertEquals(200, json.readTree(detail.body()).path("code").asInt(), detail.body());
                assertEquals(
                        conversation,
                        json.readTree(detail.body()).path("data").path("id").asText());
                capture("conversations/get", Map.of("conversationId", conversation), detail);
                assertNotEquals(
                        200,
                        json.readTree(call(base, "GET", "/api/v1/conversations/" + conversation, null, 99)
                                        .body())
                                .path("code")
                                .asInt());
                capture(
                        "conversations/members",
                        Map.of("conversationId", conversation),
                        call(base, "GET", "/api/v1/conversations/" + conversation + "/members", null, 1));
                capture(
                        "conversations/rename",
                        Map.of("conversationId", conversation, "name", "Renamed"),
                        call(base, "PATCH", "/api/v1/conversations/" + conversation, Map.of("name", "Renamed"), 1));
                var uploadBody = Map.of(
                        "conversationId",
                        conversation,
                        "clientRequestId",
                        "upload",
                        "name",
                        "test.html",
                        "mimeType",
                        "text/html",
                        "size",
                        3,
                        "sha256",
                        ChatValues.digest("abc"));
                var intent = call(base, "POST", "/api/v1/attachments", uploadBody, 1);
                capture("attachments/create", uploadBody, intent);
                var data = json.readTree(intent.body()).path("data");
                String uploadUrl = data.path("uploadUrl").asText();
                assertTrue(uploadUrl.startsWith("https://example.org" + prefix + "/api/"));
                var uri = URI.create(uploadUrl);
                String local = base + uri.getRawPath().substring(prefix.length()) + "?" + uri.getRawQuery();
                try (var client = HttpClient.newHttpClient()) {
                    var tampered = client.send(
                            HttpRequest.newBuilder(URI.create(local))
                                    .header("Content-Type", "text/html")
                                    .header("Content-Disposition", AttachmentService.disposition("other.html"))
                                    .PUT(HttpRequest.BodyPublishers.ofString("abc"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(
                            ProtocolError.INVALID_ARGUMENT.code,
                            json.readTree(tampered.body()).path("code").asInt());
                    var put = client.send(
                            HttpRequest.newBuilder(URI.create(local))
                                    .header("Content-Type", "text/html")
                                    .header("Content-Disposition", AttachmentService.disposition("test.html"))
                                    .PUT(HttpRequest.BodyPublishers.ofString("abc"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, json.readTree(put.body()).path("code").asInt(), put.body());
                    var overwrite = client.send(
                            HttpRequest.newBuilder(URI.create(local))
                                    .header("Content-Type", "text/html")
                                    .header("Content-Disposition", AttachmentService.disposition("test.html"))
                                    .PUT(HttpRequest.BodyPublishers.ofString("xyz"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(
                            ProtocolError.ATTACHMENT_UNAVAILABLE.code,
                            json.readTree(overwrite.body()).path("code").asInt());
                }
                var file = Map.of(
                        "clientRequestId",
                        "file-message",
                        "requestCreatedAt",
                        UtcTimestamp.format(Instant.now()),
                        "content",
                        Map.of(
                                "format",
                                "markdown",
                                "text",
                                "file",
                                "mentions",
                                List.of(),
                                "attachmentIds",
                                List.of(data.path("attachmentId").asText())));
                app.getBean(MessageService.class)
                        .send(
                                new ChatActor(1, UserType.HUMAN, null),
                                Long.parseLong(conversation),
                                json.convertValue(file, SendMessageRequest.class),
                                false);
                var history = call(base, "GET", "/api/v1/conversations/" + conversation + "/messages", null, 1);
                var download = json.readTree(history.body())
                        .at("/data/items/0/content/attachments/0/url")
                        .asText();
                assertFalse(download.isBlank(), history.body());
                var link = URI.create(download);
                try (var client = HttpClient.newHttpClient()) {
                    var get = client.send(
                            HttpRequest.newBuilder(URI.create(base
                                            + link.getRawPath().substring(prefix.length()) + "?" + link.getRawQuery()))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals("abc", get.body());
                    assertTrue(get.headers()
                            .firstValue("Content-Disposition")
                            .orElseThrow()
                            .startsWith("attachment"));
                    assertEquals(
                            "nosniff",
                            get.headers().firstValue("X-Content-Type-Options").orElseThrow());
                    String key = app.getBean(JdbcTemplate.class)
                            .queryForObject("SELECT object_key FROM attachment_object LIMIT 1", String.class);
                    var anonymous = client.send(
                            HttpRequest.newBuilder(URI.create(endpoint + "/attachments/" + key))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(403, anonymous.statusCode());
                }
                verifyDelivery(app, base, prefix, conversation);
                verifyJsonUpload(base, prefix, conversation, "application/json", false);
                verifyJsonUpload(base, prefix, conversation, "application/problem+json", true);
                verifyOversizedJsonUpload(base, prefix, conversation);
            }
        }
    }

    void verifyDelivery(ConfigurableApplicationContext app, String base, String prefix, String conversation)
            throws Exception {
        assertInstanceOf(DeliveryBridge.class, app.getBean(TurnBridge.class));
        int port = app.getBean(WebSocketServer.class).port();
        var webFrames = new Frames();
        var agentFrames = new Frames();
        try (var client = HttpClient.newHttpClient()) {
            var web = client.newWebSocketBuilder()
                    .buildAsync(URI.create("ws://127.0.0.1:" + port + prefix + "/ws/web/v1?ticket=web"), webFrames)
                    .join();
            var agent = client.newWebSocketBuilder()
                    .buildAsync(
                            URI.create("ws://127.0.0.1:" + port + prefix + "/ws/agent/v1?ticket=agent"), agentFrames)
                    .join();
            try {
                web.sendText(Files.readString(Path.of("src/test/resources/fixtures/web/v1/hello.json")), true)
                        .join();
                webFrames.next("welcome");
                var hello = json.readTree(Files.readString(Path.of("src/test/resources/fixtures/agent/v1/hello.json")));
                agent.sendText(json.writeValueAsString(hello), true).join();
                agentFrames.next("welcome");
                var administrativeStatus = internal(base, "GET", "/internal/v1/chat/agents/3", null, "admin");
                assertEquals(
                        hello.at("/data/client/version").asText(),
                        json.readTree(administrativeStatus.body())
                                .at("/data/connectorVersion")
                                .asText());
                captures.add(Map.of(
                        "schema",
                        "internal/chat-agent-status.schema.json",
                        "request",
                        Map.of("agentId", "3"),
                        "response",
                        Map.of(
                                "status",
                                administrativeStatus.statusCode(),
                                "body",
                                json.readTree(administrativeStatus.body()))));
                web.sendText(
                                json.writeValueAsString(Map.of(
                                        "type",
                                        "sendMessage",
                                        "id",
                                        "m5-send",
                                        "data",
                                        Map.of(
                                                "conversationId",
                                                conversation,
                                                "clientRequestId",
                                                "m5-send",
                                                "requestCreatedAt",
                                                UtcTimestamp.format(Instant.now()),
                                                "content",
                                                Map.of(
                                                        "format",
                                                        "markdown",
                                                        "text",
                                                        "Please answer",
                                                        "mentions",
                                                        List.of("3"),
                                                        "attachmentIds",
                                                        List.of())))),
                                true)
                        .join();
                assertEquals(
                        "m5-send",
                        webFrames.next("messageAccepted").path("replyTo").asText());
                // The administrative warning above started a turn in the Agent's system conversation as well.
                var turn = agentFrames.next("turn");
                while (!conversation.equals(turn.at("/data/conversation/id").asText())) {
                    turn = agentFrames.next("turn");
                }
                String id = turn.at("/data/turnId").asText();
                assertEquals(conversation, turn.at("/data/conversation/id").asText());
                agent.sendText(
                                json.writeValueAsString(Map.of(
                                        "type",
                                        "ack",
                                        "data",
                                        Map.of("turnType", "chat", "conversationId", conversation, "turnId", id))),
                                true)
                        .join();
                agent.sendText(
                                json.writeValueAsString(Map.of(
                                        "type",
                                        "turnEvent",
                                        "data",
                                        Map.of(
                                                "turnType",
                                                "chat",
                                                "conversationId",
                                                conversation,
                                                "turnId",
                                                id,
                                                "streamType",
                                                "text",
                                                "streamSeq",
                                                "1",
                                                "text",
                                                "Socket preview"))),
                                true)
                        .join();
                assertEquals(
                        "Socket preview",
                        webFrames.next("turnStream").at("/data/text").asText());
                var result = Map.of(
                        "type",
                        "turnResult",
                        "id",
                        "result-1",
                        "data",
                        Map.of(
                                "turnType",
                                "chat",
                                "conversationId",
                                conversation,
                                "turnId",
                                id,
                                "outcome",
                                "replied",
                                "finishedAt",
                                UtcTimestamp.format(Instant.now()),
                                "reply",
                                Map.of("format", "markdown", "text", "Socket reply", "attachmentIds", List.of()),
                                "thinking",
                                Map.of("text", "Private thinking", "truncated", false, "originalBytes", 16),
                                "runtime",
                                Map.of("model", "fake-model")));
                agent.sendText(json.writeValueAsString(result), true).join();
                var ack = agentFrames.next("resultAck");
                assertEquals(id, ack.at("/data/turnId").asText());
                assertEquals("result-1", ack.path("replyTo").asText());
                agent.sendText(json.writeValueAsString(result), true).join();
                assertEquals(
                        id, agentFrames.next("resultAck").at("/data/turnId").asText());
                capture(
                        "turns/thinking",
                        Map.of("conversationId", conversation, "turnId", id),
                        call(
                                base,
                                "GET",
                                "/api/v1/conversations/" + conversation + "/agent-turns/" + id + "/thinking",
                                null,
                                1));
                var runtime = Map.of(
                        "runtimeId",
                        "fake",
                        "version",
                        "1",
                        "runMode",
                        "full",
                        "state",
                        "ready",
                        "model",
                        "fake-model");
                agent.sendText(json.writeValueAsString(Map.of("type", "runtimeStatus", "data", runtime)), true)
                        .join();
                // A following request/response fences preceding frames on this same socket.
                agent.sendText(json.writeValueAsString(result), true).join();
                agentFrames.next("resultAck");
                var runtimes = call(base, "GET", "/api/v1/agent-runtimes?agentIds=3,2", null, 1);
                capture("agents/runtimes", Map.of("agentIds", List.of("3", "2")), runtimes);
                assertEquals(
                        "fake-model",
                        json.readTree(runtimes.body())
                                .at("/data/0/runtimeStatus/model")
                                .asText());
                assertEquals(
                        "fake",
                        json.readTree(runtimes.body())
                                .at("/data/0/runtimeStatus/kind")
                                .asText());
                assertTrue(json.readTree(runtimes.body())
                        .at("/data/0/runtimeStatus/runtimeId")
                        .isMissingNode());
                assertEquals(
                        0,
                        json.readTree(call(base, "GET", "/api/v1/agent-runtimes?agentIds=3", null, 2)
                                        .body())
                                .path("data")
                                .size());
                capture(
                        "conversations/new-context",
                        Map.of("conversationId", conversation, "clientRequestId", "m5-reset"),
                        call(
                                base,
                                "POST",
                                "/api/v1/conversations/" + conversation + "/new-context",
                                Map.of("clientRequestId", "m5-reset"),
                                1));
                var captures = new ArrayList<Object>();
                captures.add(Map.of("schema", "agent/v1/turn.schema.json", "value", turn));
                captures.add(Map.of("schema", "agent/v1/result-ack.schema.json", "value", ack));
            } finally {
                web.abort();
                agent.abort();
            }
        }
    }

    final class TicketServer implements AutoCloseable {
        final HttpServer server;

        TicketServer() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                var body = json.readTree(exchange.getRequestBody().readAllBytes());
                Object value = body;
                if (exchange.getRequestURI().getPath().endsWith("/consume")) {
                    boolean agent = body.path("channel").asText().equals("agent");
                    value = new TicketAuthorization(
                            agent ? "3" : "1",
                            agent ? UserType.AGENT : UserType.HUMAN,
                            agent ? "1" : null,
                            "test",
                            1,
                            agent ? null : "generation",
                            agent ? ConnectionChannel.AGENT : ConnectionChannel.WEB);
                }
                byte[] bytes = json.writeValueAsBytes(ApiResponse.success(value, "ticket-test"));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
        }

        public void close() {
            server.stop(0);
        }
    }

    final class Frames implements WebSocket.Listener {
        final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        final StringBuilder current = new StringBuilder();

        public void onOpen(WebSocket socket) {
            socket.request(1);
        }

        public CompletionStage<?> onText(WebSocket socket, CharSequence text, boolean last) {
            current.append(text);
            if (last) {
                frames.add(current.toString());
                current.setLength(0);
            }
            socket.request(1);
            return null;
        }

        JsonNode next(String type) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (System.nanoTime() < deadline) {
                String value = frames.poll(1, TimeUnit.SECONDS);
                if (value == null) {
                    continue;
                }
                var frame = json.readTree(value);
                assertNotEquals("error", frame.path("type").asText(), value);
                if (type.equals(frame.path("type").asText())) {
                    return frame;
                }
            }
            throw new AssertionError("Missing socket frame: " + type);
        }
    }

    void verifyJsonUpload(String base, String prefix, String conversation, String mime, boolean chunked)
            throws Exception {
        String body = "{\"payload\":\"" + "x".repeat(2_097_152) + "\"}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        var intent = call(
                base,
                "POST",
                "/api/v1/attachments",
                Map.of(
                        "conversationId",
                        conversation,
                        "clientRequestId",
                        UUID.randomUUID().toString(),
                        "name",
                        "large.json",
                        "mimeType",
                        mime,
                        "size",
                        bytes.length,
                        "sha256",
                        ChatValues.digest(body)),
                1);
        assertEquals(200, json.readTree(intent.body()).path("code").asInt(), intent.body());
        var remote =
                URI.create(json.readTree(intent.body()).at("/data/uploadUrl").asText());
        var local = URI.create(base + remote.getRawPath().substring(prefix.length()) + "?" + remote.getRawQuery());
        try (var client = HttpClient.newHttpClient()) {
            var publisher = chunked
                    ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
                    : HttpRequest.BodyPublishers.ofByteArray(bytes);
            var response = client.send(
                    HttpRequest.newBuilder(local)
                            .header("Content-Type", mime)
                            .header("Content-Disposition", AttachmentService.disposition("large.json"))
                            .PUT(publisher)
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(200, json.readTree(response.body()).path("code").asInt(), response.body());
        }
    }

    void verifyOversizedJsonUpload(String base, String prefix, String conversation) throws Exception {
        var intent = call(
                base,
                "POST",
                "/api/v1/attachments",
                Map.of(
                        "conversationId",
                        conversation,
                        "clientRequestId",
                        UUID.randomUUID().toString(),
                        "name",
                        "too-large.json",
                        "mimeType",
                        "application/json",
                        "size",
                        20 * 1024 * 1024,
                        "sha256",
                        ChatValues.digest("unused")),
                1);
        assertEquals(200, json.readTree(intent.body()).path("code").asInt(), intent.body());
        var remote =
                URI.create(json.readTree(intent.body()).at("/data/uploadUrl").asText());
        var local = URI.create(base + remote.getRawPath().substring(prefix.length()) + "?" + remote.getRawQuery());
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(
                    HttpRequest.newBuilder(local)
                            .header("Content-Type", "application/json")
                            .header("Content-Disposition", AttachmentService.disposition("too-large.json"))
                            .PUT(HttpRequest.BodyPublishers.ofInputStream(
                                    () -> new ByteArrayInputStream(new byte[20 * 1024 * 1024 + 1])))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(
                    ProtocolError.ATTACHMENT_TOO_LARGE.code,
                    json.readTree(response.body()).path("code").asInt(),
                    response.body());
        }
    }

    GenericContainer<?> proxy(int port) {
        Testcontainers.exposeHostPorts(port);
        var proxy = new GenericContainer<>("nginx:1.29-alpine")
                .withExposedPorts(80)
                .withCopyToContainer(Transferable.of("""
                events {}
                http { server { listen 80; client_max_body_size 21m;
                  location / { proxy_pass http://host.testcontainers.internal:%d; proxy_set_header Host $http_host; }
                } }
                """.formatted(port)), "/etc/nginx/nginx.conf");
        proxy.start();
        return proxy;
    }

    HttpResponse<String> call(String base, String method, String path, Object body, long user) throws Exception {
        var identity = new CurrentIdentity(
                "" + user,
                user == 3 ? CurrentIdentity.SubjectType.AGENT : CurrentIdentity.SubjectType.HUMAN,
                user == 3 ? "1" : null,
                user == 3 ? CurrentIdentity.CredentialKind.AGENT_TOKEN : CurrentIdentity.CredentialKind.HUMAN_SESSION,
                "digest",
                Instant.now().plusSeconds(60));
        String encoded = IdentitySigner.encode(identity);
        try (var client = HttpClient.newHttpClient()) {
            return client.send(
                    HttpRequest.newBuilder(URI.create(base + path))
                            .header("X-Auth-Identity", encoded)
                            .header("X-Auth-Signature", IdentitySigner.sign(encoded, SECRET))
                            .header("Content-Type", "application/json")
                            .method(
                                    method,
                                    body == null
                                            ? HttpRequest.BodyPublishers.noBody()
                                            : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    HttpResponse<String> internal(String base, String method, String path, Object body, String caller)
            throws Exception {
        long expires = Instant.now().plusSeconds(30).getEpochSecond();
        try (var client = HttpClient.newHttpClient()) {
            return client.send(
                    HttpRequest.newBuilder(URI.create(base + path))
                            .header("X-Internal-Caller", caller)
                            .header("X-Internal-Expires", "" + expires)
                            .header("X-Internal-Signature", InternalSignature.sign(caller, expires, SECRET))
                            .header("Content-Type", "application/json")
                            .method(
                                    method,
                                    body == null
                                            ? HttpRequest.BodyPublishers.noBody()
                                            : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    void capture(String schema, Object request, HttpResponse<String> response) {
        assertEquals(200, json.readTree(response.body()).path("code").asInt(), response.body());
        captures.add(Map.of(
                "schema",
                "http/v1/" + schema + ".schema.json",
                "request",
                request,
                "response",
                Map.of("status", response.statusCode(), "body", json.readTree(response.body()))));
    }
}
