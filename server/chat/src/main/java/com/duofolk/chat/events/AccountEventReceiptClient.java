package com.duofolk.chat.events;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.InternalServiceClient;
import com.duofolk.common.web.InternalServiceClients;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;

/** Reports a finished Agent cleanup to the user service; ordinary events have no receipt. */
@Component
public class AccountEventReceiptClient {
    public record Receipt(String taskId, String eventId, long recoveryGeneration) {}

    private final InternalServiceClient client;

    @Autowired
    public AccountEventReceiptClient(InternalServiceClients clients, @Value("${duofolk.user-service-url}") String url) {
        this(clients.forService(url, "chat"));
    }

    public AccountEventReceiptClient(InternalServiceClient client) {
        this.client = client;
    }

    public void send(Receipt receipt) {
        var response = client.post(
                "/internal/v1/user-events/receipts", receipt, new ParameterizedTypeReference<ApiResponse<Void>>() {});
        if (response == null || response.code() != 200) {
            throw new IllegalStateException("Account service did not accept the event receipt");
        }
    }
}
