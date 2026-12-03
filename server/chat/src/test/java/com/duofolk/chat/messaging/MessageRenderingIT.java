package com.duofolk.chat.messaging;

import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.entity.MessageReactionDO;
import com.duofolk.chat.messaging.model.MessageKind;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.messaging.model.RowKey;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.preview;
import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static com.duofolk.chat.messaging.ReadFixture.LATE;
import static com.duofolk.chat.messaging.ReadFixture.SECOND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batch renderer gives every viewer the same views, field by field, as the per-message rendering it replaced.
 * {@link PerMessage} is that rendering as it was, one query per relation and message, kept here as the reference.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MessageRenderingIT {
    ReadFixture fixture;

    @BeforeAll
    void start() {
        fixture = new ReadFixture();
    }

    @AfterAll
    void stop() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    void everyViewerSeesWhatThePerMessageRenderingShowed() {
        fixture.reset();
        var f = fixture;
        long c = f.group("parity");
        f.unit(c);
        long early = f.send(c, SECOND, "before the late member's start");
        f.unit(c);
        long lateStart = f.jdbc.queryForObject("SELECT last_seq FROM conversation WHERE id=?", Long.class, c);
        f.jdbc.update(
                "UPDATE conversation_member SET visible_from_seq=? WHERE conversation_id=? AND user_id=?",
                lateStart,
                c,
                LATE.id());
        // Quotes of a source the late member cannot see, of a deleted source and of a recalled one.
        f.send(c, SECOND, new MessageContent("markdown", "old quote", List.of(), List.of(), Long.toString(early)));
        long deletedSource = f.send(c, FIRST, "deleted by the second person");
        f.messages.delete(SECOND, c, deletedSource);
        f.send(c, FIRST, new MessageContent("markdown", "q2", List.of(), List.of(), Long.toString(deletedSource)));
        long recalled = f.send(c, SECOND, "recalled");
        f.send(c, FIRST, new MessageContent("markdown", "q3", List.of(), List.of(), Long.toString(recalled)));
        f.jdbc.update("UPDATE message SET status='recalled' WHERE conversation_id=? AND id=?", c, recalled);
        // A quote recorded only in the message row, as the earliest sends wrote it.
        long legacy = f.send(c, SECOND, "legacy quote");
        f.jdbc.update("UPDATE message SET quote_message_id=? WHERE conversation_id=? AND id=?", early, c, legacy);
        long record = f.send(c, FIRST, "a forwarded record");
        f.attachment(c, record, Instant.now().plusSeconds(3600));
        f.jdbc.update(
                "UPDATE message SET content=JSON_SET(content, '$.record', JSON_OBJECT('title', 'r'))"
                        + " WHERE conversation_id=? AND id=?",
                c,
                record);
        long expired = f.send(c, SECOND, "past retention");
        f.jdbc.update(
                "UPDATE message SET sent_at=TIMESTAMPADD(YEAR, -2, sent_at) WHERE conversation_id=? AND id=?",
                c,
                expired);
        long ownTurn = f.send(c, FIRST, "a turn that is still running");
        f.turn(c, ownTurn, "processing", null);

        var reference = new PerMessage(f);
        var renderer = f.mappers.renderer(f.view);
        var rows = f.mappers.messages.listHistory(c, 0, Long.MAX_VALUE, true, 1000);
        int compared = 0;
        for (var viewer : List.of(FIRST.id(), SECOND.id(), ReadFixture.AGENT, LATE.id())) {
            var member = f.mappers.members.selectMember(c, viewer);
            var visible = rows.stream()
                    .filter(row -> row.getSeq() >= member.getVisibleFromSeq())
                    .toList();
            var expected = new ArrayList<Map<String, Object>>();
            for (var row : visible) {
                var value = reference.visible(viewer, member, row);
                if (value != null) {
                    expected.add(value);
                }
            }
            assertEquals(json(expected), json(renderer.history(viewer, visible)), "history of " + viewer);

            var keys = rows.stream().map(row -> new RowKey(c, row.getId())).toList();
            var views = renderer.views(viewer, keys, List.of()).messages();
            var byKey = new ArrayList<Map<String, Object>>();
            for (var row : rows) {
                var value = views.get(new RowKey(c, row.getId()));
                if (value != null) {
                    byKey.add(value);
                }
            }
            assertEquals(json(expected), json(byKey), "messages by key for " + viewer);
            compared += expected.size();
        }
        for (var row : rows) {
            assertEquals(json(reference.shared(row, false)), json(renderer.shared(row, false)), "delivery");
            assertEquals(json(reference.shared(row, true)), json(renderer.shared(row, true)), "first delivery");
        }
        assertTrue(compared >= 50, "compared " + compared);
        var text = json(rows.stream()
                .map(row -> reference.visible(1, f.mappers.members.selectMember(c, 1), row))
                .toList());
        for (String field : List.of(
                "\"hasThinking\"",
                "\"agentTurns\":[{",
                "\"error\"",
                "\"available\":false",
                "\"available\":true",
                "\"emoji\"",
                "\"status\":\"expired\"",
                "/download?expires=")) {
            assertTrue(text.contains(field), field);
        }
    }

    /** Attachment links are signed for the second they are rendered in. */
    String json(Object value) {
        return fixture.db
                .json
                .writeValueAsString(value)
                .replaceAll("expires=\\d+&signature=[^\"]+", "expires=_")
                .replaceAll("\"expiresAt\":\"[^\"]+\"", "\"expiresAt\":_");
    }

    /** The rendering of a single message as the history, sync and push paths did it before the batch renderer. */
    static final class PerMessage {
        private final ReadFixture f;

        PerMessage(ReadFixture f) {
            this.f = f;
        }

        Map<String, Object> visible(long viewer, ConversationMemberDO member, MessageDO row) {
            return render(viewer, member, row, false, true);
        }

        Map<String, Object> shared(MessageDO row, boolean fresh) {
            return render(-1, null, row, fresh, false);
        }

        private Map<String, Object> quote(long conversation, ConversationMemberDO member, long quoted) {
            var quote = map("messageId", Long.toString(quoted), "available", false);
            MessageDO source = f.mappers.messages.selectQuotable(
                    conversation, quoted, member.getVisibleFromSeq(), f.db.messageCutoff(), member.getUserId());
            if (source != null) {
                quote.putAll(map(
                        "available",
                        true,
                        "seq",
                        Long.toString(source.getSeq()),
                        "senderId",
                        Long.toString(source.getSenderId()),
                        "text",
                        preview(
                                f.db.json
                                        .readTree(source.getContent())
                                        .path("text")
                                        .asText(),
                                240)));
            }
            return quote;
        }

        @SuppressWarnings("unchecked")
        private Map<String, Object> render(
                long viewer, ConversationMemberDO member, MessageDO row, boolean fresh, boolean personal) {
            long conversation = row.getConversationId();
            long message = row.getId();
            if (row.getSentAt().isBefore(f.db.messageCutoff())
                    || personal && !fresh && f.mappers.deletions.countDeletion(conversation, viewer, message) > 0) {
                return null;
            }
            var value = map(
                    "id",
                    Long.toString(message),
                    "conversationId",
                    Long.toString(conversation),
                    "seq",
                    Long.toString(row.getSeq()),
                    "kind",
                    row.getKind().value(),
                    "status",
                    row.getStatus().value(),
                    "sentAt",
                    row.getSentAt(),
                    "messageVersion",
                    row.getMessageVersion());
            if (row.getSenderId() != null) {
                value.put(
                        "sender",
                        map(
                                "id",
                                Long.toString(row.getSenderId()),
                                "type",
                                row.getSenderType() == null
                                        ? null
                                        : row.getSenderType().value()));
            }
            if (row.getTurnId() != null) {
                var turn = map(
                        "id",
                        Long.toString(row.getTurnId()),
                        "triggerMessageId",
                        row.getTriggerMessageId().toString());
                if (f.mappers.agentTurns.countThinking(
                                conversation,
                                row.getTurnId(),
                                Instant.now().minusSeconds(f.db.thinkingRetentionDays() * 86400L))
                        > 0) {
                    turn.put("hasThinking", true);
                }
                value.put("turn", turn);
            }
            if (row.getStatus() == MessageStatus.NORMAL) {
                var content = f.db.json.readValue(row.getContent(), Map.class);
                boolean attached = !fresh || content.get("attachments") instanceof List<?> list && !list.isEmpty();
                if (row.getKind() == MessageKind.USER) {
                    content.put(
                            "attachments",
                            content.containsKey("record") || !attached
                                    ? List.of()
                                    : f.attachments.references(conversation, message));
                }
                value.put("content", content);
                var quoted = !personal || fresh && row.getQuoteMessageId() == null
                        ? List.<Long>of()
                        : f.mappers.quotes.listSources(conversation, message);
                if (personal && quoted.isEmpty() && row.getQuoteMessageId() != null) {
                    quoted = List.of(row.getQuoteMessageId());
                }
                if (!quoted.isEmpty()) {
                    var quoteViews = quoted.stream()
                            .map(source -> quote(conversation, member, source))
                            .toList();
                    value.put("quotes", quoteViews);
                    value.put("quote", quoteViews.getFirst());
                }
                var reactionViews = new LinkedHashMap<String, List<String>>();
                for (MessageReactionDO reaction : fresh
                        ? List.<MessageReactionDO>of()
                        : f.mappers.reactions.listByMessage(conversation, message)) {
                    reactionViews
                            .computeIfAbsent(reaction.getEmoji(), key -> new ArrayList<>())
                            .add(Long.toString(reaction.getUserId()));
                }
                value.put(
                        "reactions",
                        reactionViews.entrySet().stream()
                                .map(entry -> map(
                                        "emoji",
                                        entry.getKey(),
                                        "count",
                                        entry.getValue().size(),
                                        "mine",
                                        entry.getValue().contains(Long.toString(viewer)),
                                        "userIds",
                                        entry.getValue()))
                                .toList());
                if (row.getSenderId() != null && row.getSenderId() == viewer) {
                    value.put(
                            "agentTurns",
                            fresh
                                    ? List.of()
                                    : f.turnRecords.states(
                                            conversation, viewer, List.of(), List.of(Long.toString(message))));
                }
            }
            return value;
        }
    }
}
