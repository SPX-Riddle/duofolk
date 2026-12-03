package com.duofolk.admin;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.config.DeploymentProperties;
import com.duofolk.common.web.InternalServiceClient;
import com.duofolk.common.web.InternalServiceClients;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Component
public class ManagementBackend {
    private final InternalServiceClient users;
    private final InternalServiceClient chat;
    private final String prefix;

    public ManagementBackend(
            DeploymentProperties deployment,
            InternalServiceClients clients,
            @Value("${duofolk.user-service-url}") String userUrl,
            @Value("${duofolk.chat-service-url}") String chatUrl) {
        users = clients.create(URI.create(userUrl), "admin");
        chat = clients.create(URI.create(chatUrl), "admin");
        prefix = deployment.basePath() == null || "/".equals(deployment.basePath()) ? "" : deployment.basePath();
    }

    public JsonNode users(Map<String, Object> query) {
        return query("/internal/v1/management/users", query);
    }

    public JsonNode user(String id, long after) {
        var detail = get(users, "/internal/v1/management/users/" + id + "?agentsAfter=" + after);
        if ("agent".equals(detail.path("type").asText())) {
            var runtime = get(chat, "/internal/v1/chat/agents/" + id);
            var object = (ObjectNode) detail;
            for (String key : List.of("online", "model", "connectorVersion")) {
                object.set(key, runtime.path(key));
            }
        }
        return detail;
    }

    public JsonNode invites(Map<String, Object> query) {
        return query("/internal/v1/management/invites", query);
    }

    private JsonNode query(String path, Map<String, Object> parameters) {
        String query =
                parameters.keySet().stream().map(key -> key + "={" + key + "}").collect(Collectors.joining("&"));
        try {
            return unwrap(users.get(prefix + path + "?" + query, parameters, JsonNode.class));
        } catch (RestClientException failure) {
            throw unavailable();
        }
    }

    public JsonNode execute(String action, Map<String, Object> body) {
        if ("warning".equals(action)) {
            return post(chat, "/internal/v1/chat/warnings", body);
        }
        return post(users, "/internal/v1/management/operations", body);
    }

    public JsonNode receipt(String action, String operation) {
        return "warning".equals(action)
                ? get(chat, "/internal/v1/chat/warnings/" + operation)
                : get(users, "/internal/v1/management/operations/" + operation + "?action=" + action);
    }

    private JsonNode get(InternalServiceClient client, String path) {
        try {
            return unwrap(client.get(prefix + path, JsonNode.class));
        } catch (RestClientException failure) {
            throw unavailable();
        }
    }

    private JsonNode post(InternalServiceClient client, String path, Object body) {
        try {
            return unwrap(client.post(prefix + path, body, JsonNode.class));
        } catch (RestClientException failure) {
            throw unavailable();
        }
    }

    private static JsonNode unwrap(JsonNode envelope) {
        if (envelope == null || !envelope.path("code").isInt()) {
            throw unavailable();
        }
        int code = envelope.path("code").asInt();
        if (code != 200) {
            throw new ApiException(
                    ErrorCode.fromCode(code),
                    envelope.path("message").asText("Management request rejected"),
                    envelope.path("data").isNull() || envelope.path("data").isMissingNode()
                            ? null
                            : JacksonDefaults.mapper().convertValue(envelope.path("data"), Object.class));
        }
        return envelope.path("data");
    }

    private static ApiException unavailable() {
        return new ApiException(ErrorCode.UNAVAILABLE, "Management service is temporarily unavailable");
    }
}
