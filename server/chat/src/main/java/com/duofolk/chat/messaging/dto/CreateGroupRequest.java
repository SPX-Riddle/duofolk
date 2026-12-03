package com.duofolk.chat.messaging.dto;

import java.util.List;

public record CreateGroupRequest(String clientRequestId, String name, List<String> memberIds) {}
