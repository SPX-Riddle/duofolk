package com.duofolk.chat.messaging.dto;

import com.duofolk.chat.messaging.model.ForwardMode;

import java.util.List;

public record ForwardSource(String conversationId, List<String> messageIds, ForwardMode mode) {}
