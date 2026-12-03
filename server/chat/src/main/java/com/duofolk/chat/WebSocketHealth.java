package com.duofolk.chat;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

@Component("webSocket")
public class WebSocketHealth implements HealthIndicator {
    private final ChatProperties chat;

    public WebSocketHealth(ChatProperties chat) {
        this.chat = chat;
    }

    public Health health() {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress(chat.wsHost(), chat.wsPort()), 500);
            return Health.up().build();
        } catch (IOException e) {
            return Health.down().build();
        }
    }
}
