package com.duofolk.chat.messaging.dto;

import java.time.Instant;

public record SendMessageRequest(String clientRequestId, Instant requestCreatedAt, MessageContent content) {}
