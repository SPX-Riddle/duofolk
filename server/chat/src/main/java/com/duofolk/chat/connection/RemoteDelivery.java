package com.duofolk.chat.connection;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/** Applies a frame another replica routed to one of this replica's connections. */
final class RemoteDelivery {
    private RemoteDelivery() {}

    static void apply(WebSocketPeer peer, String kind, JsonNode value, ConnectionEvents events, JsonMapper json) {
        if (kind.equals("replace")) {
            peer.close(value.path("data").path("code").asInt(4002));
            return;
        }
        if (kind.equals("close")) {
            var auth = peer.context.authorization();
            var data = value.path("data");
            if (!data.path("credential").isNull()
                    && !data.path("credential").asText().equals(auth.credentialId())) {
                return;
            }
            if (!data.path("except").isNull() && data.path("except").asText().equals(auth.credentialId())) {
                return;
            }
            if (!data.path("maximumVersion").isNull()
                    && auth.statusVersion() > data.path("maximumVersion").asLong()) {
                return;
            }
            peer.expire(data.path("code").asInt());
            return;
        }
        try {
            if (kind.equals("delivery")) {
                var conversation = value.path("data").path("conversationId");
                events.deliveryAvailable(
                        peer.context, conversation.isString() ? Long.valueOf(conversation.asText()) : null);
            } else {
                @SuppressWarnings("unchecked")
                Map<String, Object> frame = json.convertValue(value.path("data"), Map.class);
                if (events.allowsPush(peer.context, frame)) {
                    peer.enqueue(frame);
                }
            }
        } catch (ApiException failure) {
            if (!failure.error().equals(ErrorCode.AUTH_SERVICE_UNAVAILABLE)) {
                peer.expire(failure.error().name().equals("ACCOUNT_BANNED") ? 4005 : 4003);
            }
        }
    }
}
