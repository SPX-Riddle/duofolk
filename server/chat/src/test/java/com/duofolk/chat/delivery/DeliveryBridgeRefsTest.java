package com.duofolk.chat.delivery;

import com.duofolk.chat.messaging.AgentConnectionLifecycle;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DeliveryBridgeRefsTest {
    @Test
    void parsesChatAndEventReferencesWithIndependentTypeIdentity() {
        var refs = DeliveryBridge.refs(List.of(
                Map.of("turnType", "chat", "conversationId", "4", "turnId", "7"),
                Map.of("turnType", "event", "turnId", "7")));

        assertEquals(
                List.of(
                        new AgentConnectionLifecycle.TurnRef("chat", 4L, 7L),
                        new AgentConnectionLifecycle.TurnRef("event", null, 7L)),
                refs);
    }

    @Test
    void rejectsUnknownTypesAndConversationIdsOnEventReferences() {
        assertThrows(
                RuntimeException.class,
                () -> DeliveryBridge.refs(List.of(Map.of("turnType", "future", "turnId", "7"))));
        assertThrows(
                RuntimeException.class,
                () -> DeliveryBridge.refs(List.of(Map.of("turnType", "event", "conversationId", "4", "turnId", "7"))));
    }
}
