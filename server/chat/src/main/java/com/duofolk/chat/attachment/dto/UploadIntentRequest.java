package com.duofolk.chat.attachment.dto;

/** turnId binds an Agent's output file to a turn in flight; replyFullText is the one long-reply file. */
public record UploadIntentRequest(
        String conversationId,
        String clientRequestId,
        String name,
        String mimeType,
        long size,
        String sha256,
        String turnId,
        String purpose) {}
