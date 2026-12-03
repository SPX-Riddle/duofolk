package com.duofolk.user.connection;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConnectionTicketServiceTest {
    @Test
    void publicPrefixAppearsExactlyOnceInHandshakeUrl() {
        assertEquals(
                "wss://example.org/nested/chat/ws/web/v1?ticket=dft_test",
                ConnectionTicketController.socketUrl(
                        "https://example.org/nested/chat/", "/nested/chat", "web", "dft_test"));
        assertEquals(
                "ws://example.org/nested/chat/ws/agent/v1?ticket=dft_test",
                ConnectionTicketController.socketUrl("http://example.org", "/nested/chat", "agent", "dft_test"));
        assertEquals(
                "ws://example.org/ws/web/v1?ticket=dft_test",
                ConnectionTicketController.socketUrl("http://example.org", "", "web", "dft_test"));
    }
}
