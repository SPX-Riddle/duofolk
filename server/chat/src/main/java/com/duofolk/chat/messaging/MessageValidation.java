package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
import com.duofolk.common.core.protocol.ProtocolLimits;

import java.util.HashSet;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.requestId;

/** Protocol validation shared by sends and turn replies. */
final class MessageValidation {
    private MessageValidation() {}

    static void validate(SendMessageRequest request, int maximumText, int maximumAttachments) {
        if (request == null || request.requestCreatedAt() == null) {
            throw fail("INVALID_ARGUMENT");
        }
        requestId(request.clientRequestId());
        validateContent(request.content(), maximumText, maximumAttachments);
    }

    static void validateContent(MessageContent content, int maximumText, int maximum) {
        if (content == null
                || !"markdown".equals(content.format())
                || content.text() == null
                || content.mentions() == null
                || content.attachmentIds() == null) {
            throw fail("INVALID_MESSAGE");
        }
        if (content.text().codePointCount(0, content.text().length()) > maximumText) {
            throw fail("MESSAGE_TOO_LONG");
        }
        if (content.attachmentIds().size() > maximum) {
            throw fail("TOO_MANY_ATTACHMENTS");
        }
        if (content.text().isBlank() && content.attachmentIds().isEmpty() && content.forward() == null) {
            throw fail("INVALID_MESSAGE");
        }
        MessageForwarding.validate(content.forward());
        if (content.forward() != null
                && (!content.attachmentIds().isEmpty()
                        || !content.mentions().isEmpty()
                        || !content.quotes().isEmpty())) {
            throw fail("INVALID_ARGUMENT");
        }
        if (content.quoteMessageId() != null && content.quoteMessageIds() != null) {
            throw fail("INVALID_ARGUMENT");
        }
        if (content.quoteMessageIds() != null
                && (content.quoteMessageIds().isEmpty()
                        || content.quoteMessageIds().size() > ProtocolLimits.MAX_QUOTES
                        || new HashSet<>(content.quoteMessageIds()).size()
                                != content.quoteMessageIds().size())) {
            throw fail("INVALID_ARGUMENT");
        }
        if (new HashSet<>(content.mentions()).size() != content.mentions().size()
                || new HashSet<>(content.attachmentIds()).size()
                        != content.attachmentIds().size()) {
            throw fail("INVALID_ARGUMENT");
        }
        if (content.mentions().size() > 500) {
            throw fail("INVALID_ARGUMENT");
        }
        for (var attachment : content.attachmentIds()) {
            id(attachment);
        }
        for (var quoted : content.quotes()) {
            id(quoted);
        }
    }
}
