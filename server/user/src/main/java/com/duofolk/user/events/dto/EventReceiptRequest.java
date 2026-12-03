package com.duofolk.user.events.dto;

public record EventReceiptRequest(String taskId, String eventId, long recoveryGeneration) {}
