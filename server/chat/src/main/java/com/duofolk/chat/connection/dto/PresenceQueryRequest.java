package com.duofolk.chat.connection.dto;

import java.util.List;

public record PresenceQueryRequest(List<String> userIds) {}
