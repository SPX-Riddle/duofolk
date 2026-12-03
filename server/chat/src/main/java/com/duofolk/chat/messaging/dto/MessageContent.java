package com.duofolk.chat.messaging.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

public record MessageContent(
        String format,
        String text,
        List<String> mentions,
        List<String> attachmentIds,
        @JsonInclude(JsonInclude.Include.NON_NULL) String quoteMessageId,
        @JsonInclude(JsonInclude.Include.NON_NULL) ForwardSource forward,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<String> quoteMessageIds) {
    public MessageContent(String format, String text, List<String> mentions, List<String> attachmentIds) {
        this(format, text, mentions, attachmentIds, null, null, null);
    }

    public MessageContent(
            String format, String text, List<String> mentions, List<String> attachmentIds, String quoteMessageId) {
        this(format, text, mentions, attachmentIds, quoteMessageId, null, null);
    }

    public MessageContent(
            String format,
            String text,
            List<String> mentions,
            List<String> attachmentIds,
            String quoteMessageId,
            ForwardSource forward) {
        this(format, text, mentions, attachmentIds, quoteMessageId, forward, null);
    }
    /** Sources in sender order; the single-quote field is the one-item form of the list. */
    public List<String> quotes() {
        return quoteMessageIds != null ? quoteMessageIds : quoteMessageId != null ? List.of(quoteMessageId) : List.of();
    }
}
