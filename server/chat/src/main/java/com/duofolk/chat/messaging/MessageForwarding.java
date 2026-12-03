package com.duofolk.chat.messaging;

import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.messaging.dto.ForwardSource;
import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.entity.MessageForwardEntryDO;
import com.duofolk.chat.messaging.mapper.MessageForwardEntryMapper;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.model.ForwardMode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.preview;

/**
 * Only the fields explicitly selected here can leave the source conversation. The sources are read before the
 * forwarding message is written, without locks; their attachments are copied in the transaction that writes it.
 */
public class MessageForwarding {

    private final MessageMapper messages;
    private final MessageForwardEntryMapper entries;
    private final ChatAccounts accounts;
    private final AttachmentService attachments;
    private final JsonMapper json;

    /** The sources of a forward in the sender's order, their senders' names, and the message's content. */
    public record Prepared(
            long source,
            ForwardMode mode,
            List<MessageDO> rows,
            List<String> senderNames,
            Map<String, Object> content) {}

    public MessageForwarding(
            MessageMapper messages,
            MessageForwardEntryMapper entries,
            ChatAccounts accounts,
            AttachmentService attachments,
            JsonMapper json) {
        this.messages = messages;
        this.entries = entries;
        this.accounts = accounts;
        this.attachments = attachments;
        this.json = json;
    }

    public static void validate(ForwardSource source) {
        if (source == null) {
            return;
        }
        id(source.conversationId());
        if (source.messageIds() == null
                || source.messageIds().isEmpty()
                || source.messageIds().size() > 50
                || new HashSet<>(source.messageIds()).size()
                        != source.messageIds().size()
                || source.mode() == null
                || source.mode() == ForwardMode.INDIVIDUAL
                        && source.messageIds().size() != 1) {
            throw fail("INVALID_ARGUMENT");
        }
        source.messageIds().forEach(ChatValues::id);
    }

    /**
     * Reads the sources the sender may see, all in one statement, and their senders' names in one call; a source that
     * is gone, deleted for the sender or from before they joined fails the forward.
     */
    public Prepared prepare(ChatActor actor, MessageContent request, int maximumText, Instant cutoff) {
        actor.human();
        ForwardSource source = request.forward();
        long conversation = id(source.conversationId());
        var ids = source.messageIds().stream().map(ChatValues::id).toList();
        var found = new HashMap<Long, MessageDO>();
        messages.listQuotableBy(conversation, ids, actor.id(), cutoff).forEach(row -> found.put(row.getId(), row));
        var rows = new ArrayList<MessageDO>();
        for (long messageId : ids) {
            var row = found.get(messageId);
            if (row == null) {
                throw fail("NOT_FOUND");
            }
            if (json.readTree(row.getContent()).has("forwarded")) {
                throw fail("INVALID_ARGUMENT");
            }
            rows.add(row);
        }
        var profiles = accounts.displayProfiles(
                new HashSet<>(rows.stream().map(MessageDO::getSenderId).toList()));
        var names = new ArrayList<String>();
        for (var row : rows) {
            var profile = profiles.get(row.getSenderId());
            if (profile == null) {
                throw fail("NOT_FOUND");
            }
            names.add(profile.nickname());
        }
        String body = request.text();
        if (source.mode() == ForwardMode.INDIVIDUAL) {
            body = (body.isBlank() ? "" : body + "\n\n") + text(rows.getFirst());
            if (body.codePointCount(0, body.length()) > maximumText) {
                throw fail("MESSAGE_TOO_LONG");
            }
        }
        var value = map(
                "format", "markdown", "text", body, "mentions", List.of(), "attachments", List.of(), "forwarded", true);
        if (source.mode() == ForwardMode.MERGED) {
            value.put(
                    "record",
                    map(
                            "count",
                            rows.size(),
                            "preview",
                            IntStream.range(0, Math.min(3, rows.size()))
                                    .mapToObj(i ->
                                            map("senderName", names.get(i), "text", preview(text(rows.get(i)), 120)))
                                    .toList()));
        }
        return new Prepared(conversation, source.mode(), rows, names, value);
    }

    /**
     * In the transaction that inserted the forwarding message: copies the sources' attachments and stores the
     * entries, with the same statements however many sources there are. Returns the message's content when copied
     * attachments changed it, otherwise null.
     */
    public Map<String, Object> bind(Prepared prepared, long target, long message) {
        // Only a source that lists attachments has references to copy.
        var attached = prepared.rows().stream()
                .filter(row ->
                        !json.readTree(row.getContent()).path("attachments").isEmpty())
                .map(MessageDO::getId)
                .toList();
        var copies = attachments.forwardAll(prepared.source(), attached, target, message);
        var stored = new ArrayList<MessageForwardEntryDO>();
        boolean copied = false;
        for (int index = 0; index < prepared.rows().size(); index++) {
            var row = prepared.rows().get(index);
            var files = copies.getOrDefault(row.getId(), List.of());
            copied |= !files.isEmpty();
            var entry = map(
                    "index",
                    index,
                    "available",
                    true,
                    "senderName",
                    prepared.senderNames().get(index),
                    "sentAt",
                    row.getSentAt(),
                    "text",
                    text(row),
                    "attachmentIds",
                    files);
            var item = new MessageForwardEntryDO();
            item.setConversationId(target);
            item.setMessageId(message);
            item.setEntryIndex(index);
            item.setSnapshot(json.writeValueAsString(entry));
            stored.add(item);
        }
        entries.insertEntries(stored);
        if (prepared.mode() != ForwardMode.INDIVIDUAL || !copied) {
            return null;
        }
        var content = new LinkedHashMap<>(prepared.content());
        content.put("attachments", attachments.references(target, message));
        return content;
    }

    private String text(MessageDO row) {
        return json.readTree(row.getContent()).path("text").asText();
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> page(long conversation, long message, String cursor, int limit) {
        int start = 0;
        try {
            if (cursor != null) {
                start = Integer.parseInt(cursor);
            }
        } catch (NumberFormatException invalid) {
            throw fail("INVALID_ARGUMENT");
        }
        if (start < 0 || start > 50 || limit < 1 || limit > 20) {
            throw fail("INVALID_ARGUMENT");
        }
        var rows = entries.listSnapshots(conversation, message, start, limit + 1);
        var files = attachments.references(conversation, message);
        var items = new ArrayList<Map<String, Object>>();
        for (var row : rows.stream().limit(limit).toList()) {
            var entry = new LinkedHashMap<String, Object>(json.readValue(row, Map.class));
            var ids = (List<String>) entry.remove("attachmentIds");
            entry.put(
                    "attachments",
                    files.stream()
                            .filter(file -> ids.contains(file.get("id").toString()))
                            .toList());
            items.add(entry);
        }
        return map("items", items, "nextCursor", rows.size() > limit ? Integer.toString(start + limit) : null);
    }
}
