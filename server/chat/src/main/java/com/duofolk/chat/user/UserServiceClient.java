package com.duofolk.chat.user;

import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.web.InternalServiceClient;
import com.duofolk.common.web.InternalServiceClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Internal signed transport. A dependency failure is never a negative friendship or an authorized identity. */
@Component
public class UserServiceClient {
    private static final Logger LOG = LoggerFactory.getLogger(UserServiceClient.class);
    private final InternalServiceClient client;

    @Autowired
    public UserServiceClient(InternalServiceClients clients, @Value("${duofolk.user-service-url}") String url) {
        this(clients.forService(url, "chat"));
    }

    public UserServiceClient(InternalServiceClient client) {
        this.client = client;
    }

    /** One friendship question; it is answered by the batch endpoint like every other check. */
    public FriendCheckResponse friends(String userId, String friendId) {
        return friends(List.of(new FriendCheckRequest.Pair(userId, friendId))).getFirst();
    }

    /** The answers to these pairs, in request order. */
    public List<FriendCheckResponse> friends(List<FriendCheckRequest.Pair> pairs) {
        var result = invoke(
                () -> client.post(
                        "/internal/v1/friends/check",
                        new FriendCheckRequest(pairs),
                        new ParameterizedTypeReference<ApiResponse<List<FriendCheckResponse>>>() {}),
                false);
        for (var answer : result) {
            if (!answer.friends() && !"NOT_FRIENDS".equals(answer.reason())) {
                throw unavailable(false);
            }
        }
        return result;
    }

    /** The Agent summaries among these IDs; the ones that are not Agents are omitted. */
    public List<AgentSummary> agents(List<String> ids) {
        return invoke(
                () -> client.post(
                        "/internal/v1/agents/batch",
                        Map.of("ids", ids),
                        new ParameterizedTypeReference<ApiResponse<List<AgentSummary>>>() {}),
                false);
    }

    public List<UserProfile> profiles(List<String> ids) {
        return invoke(
                () -> client.post(
                        "/internal/v1/profiles/batch",
                        Map.of("ids", ids),
                        new ParameterizedTypeReference<ApiResponse<List<UserProfile>>>() {}),
                false);
    }

    /** One page of friend IDs for each user, after its own cursor ("0" for the first page); at most 100 users. */
    public List<FriendList> friendLists(Map<String, String> after) {
        var users = after.entrySet().stream()
                .map(cursor -> Map.of("userId", cursor.getKey(), "after", cursor.getValue()))
                .toList();
        return invoke(
                () -> client.post(
                        "/internal/v1/friends/lists",
                        Map.of("users", users),
                        new ParameterizedTypeReference<ApiResponse<List<FriendList>>>() {}),
                false);
    }

    /** Each pair is {@code userId} and {@code friendId}; only the pairs that are friends come back. */
    public List<FriendRemark> friendRemarks(List<Map<String, String>> pairs) {
        return invoke(
                () -> client.post(
                        "/internal/v1/friends/remarks",
                        Map.of("pairs", pairs),
                        new ParameterizedTypeReference<ApiResponse<List<FriendRemark>>>() {}),
                false);
    }

    public TicketAuthorization consumeTicket(String ticket, ConnectionChannel channel) {
        return invoke(
                () -> client.post(
                        "/internal/v1/ws-tickets/consume",
                        Map.of("ticket", ticket, "channel", channel),
                        new ParameterizedTypeReference<ApiResponse<TicketAuthorization>>() {}),
                true);
    }

    public TicketAuthorization recheck(TicketAuthorization authorization) {
        return invoke(
                () -> client.post(
                        "/internal/v1/ws-tickets/recheck",
                        authorization,
                        new ParameterizedTypeReference<ApiResponse<TicketAuthorization>>() {}),
                true);
    }

    public TicketAuthorization activity(TicketAuthorization authorization) {
        return invoke(
                () -> client.post(
                        "/internal/v1/ws-tickets/activity",
                        authorization,
                        new ParameterizedTypeReference<ApiResponse<TicketAuthorization>>() {}),
                true);
    }

    private static <T> T invoke(Supplier<ApiResponse<T>> action, boolean authentication) {
        try {
            var response = action.get();
            if (response == null) {
                throw unavailable(authentication);
            }
            if (response.code() != 200) {
                throw new ApiException(ErrorCode.fromCode(response.code()), response.message());
            }
            if (response.data() == null) {
                throw unavailable(authentication);
            }
            return response.data();
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 401) {
                int code;
                try {
                    code = JacksonDefaults.mapper()
                            .readTree(failure.getResponseBodyAsString())
                            .path("code")
                            .asInt();
                } catch (JacksonException malformed) {
                    LOG.warn("Unreadable 401 response from the user service", malformed);
                    throw unavailable(authentication);
                }
                if (code == ErrorCode.AUTH_REQUIRED.code() || code == ErrorCode.CREDENTIAL_INVALID.code()) {
                    throw new ApiException(ErrorCode.fromCode(code), "Credential is no longer valid");
                }
            }
            LOG.warn("User service rejected an internal call", failure);
            throw unavailable(authentication);
        } catch (RestClientException failure) {
            LOG.warn("User service call failed", failure);
            throw unavailable(authentication);
        }
    }

    private static ApiException unavailable(boolean authentication) {
        return new ApiException(
                authentication ? ErrorCode.AUTH_SERVICE_UNAVAILABLE : ErrorCode.UNAVAILABLE,
                "Account service is temporarily unavailable");
    }
}
