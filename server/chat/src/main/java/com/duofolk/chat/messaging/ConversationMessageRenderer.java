package com.duofolk.chat.messaging;

import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.conversation.mapper.ConversationMemberMapper;
import com.duofolk.chat.delivery.entity.AgentTurnDO;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.entity.MessageReactionDO;
import com.duofolk.chat.messaging.mapper.MessageRenderMapper;
import com.duofolk.chat.messaging.model.MessageKind;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.messaging.model.RowKey;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.preview;

/**
 * The one implementation that turns message rows into protocol views. A page reads each relation of all its
 * messages, whatever conversations they are in, with one statement and assembles the views in memory, so it costs
 * the same number of statements however many messages it holds.
 */
@Service
public class ConversationMessageRenderer {
    private final ConversationStore db;
    private final ConversationMemberMapper members;
    private final MessageRenderMapper renders;
    private final AttachmentService attachments;

    public ConversationMessageRenderer(
            ConversationStore db,
            ConversationMemberMapper members,
            MessageRenderMapper renders,
            AttachmentService attachments) {
        this.db = db;
        this.members = members;
        this.renders = renders;
        this.attachments = attachments;
    }

    /** A page's messages by key and the requested turn states by turn key; what the viewer cannot see is absent. */
    public record Views(Map<RowKey, Map<String, Object>> messages, Map<RowKey, Map<String, Object>> turns) {}

    /** One message as this member sees it; null when it is gone, deleted for them or past retention. */
    public Map<String, Object> message(long conversation, long viewer, long message) {
        if (members.selectMember(conversation, viewer) == null) {
            throw fail("NOT_FOUND");
        }
        var key = new RowKey(conversation, message);
        return views(viewer, List.of(key), List.of()).messages().get(key);
    }

    /** The rows of a history window in their order, without expired messages and those the viewer deleted. */
    public List<Map<String, Object>> history(long viewer, List<MessageDO> rows) {
        var live = unexpired(rows);
        if (live.isEmpty()) {
            return List.of();
        }
        var deleted = new HashSet<>(renders.listDeleted(viewer, keys(live)));
        var kept = live.stream().filter(row -> !deleted.contains(key(row))).toList();
        var reads = read(viewer, kept, false, true, List.of());
        var views = new ArrayList<Map<String, Object>>(kept.size());
        for (var row : kept) {
            views.add(render(row, viewer, false, true, reads));
        }
        return views;
    }

    /** Messages and turn states by key, read for the whole page at once, for example the events of a sync page. */
    public Views views(long viewer, Collection<RowKey> messages, Collection<RowKey> turns) {
        var rows = messages.isEmpty() ? List.<MessageDO>of() : unexpired(renders.listVisible(viewer, messages));
        var reads = read(viewer, rows, false, true, turns);
        var views = new HashMap<RowKey, Map<String, Object>>();
        for (var row : rows) {
            views.put(key(row), render(row, viewer, false, true, reads));
        }
        return new Views(views, reads.requestedTurns());
    }

    /**
     * The part of a delivered message that is the same for every receiver: no deletion check, no quotes and
     * {@code mine} false in every reaction. Null when the message is past retention. {@code fresh} is a message
     * just written by a send and not read back: nobody can have deleted it, reacted to it or started a turn from it
     * yet, and it has attachments only when its row says so.
     */
    public Map<String, Object> shared(MessageDO row, boolean fresh) {
        if (unexpired(List.of(row)).isEmpty()) {
            return null;
        }
        return render(row, -1, fresh, false, read(-1, List.of(row), fresh, false, List.of()));
    }

    /**
     * {@link #shared(MessageDO, boolean)} for rows read back from the database, with each relation read once for
     * all of them. By key; a row past retention is absent.
     */
    public Map<RowKey, Map<String, Object>> shared(List<MessageDO> rows) {
        var live = unexpired(rows);
        var reads = read(-1, live, false, false, List.of());
        var views = new HashMap<RowKey, Map<String, Object>>();
        for (var row : live) {
            views.put(key(row), render(row, -1, false, false, reads));
        }
        return views;
    }

    private List<MessageDO> unexpired(List<MessageDO> rows) {
        Instant cutoff = db.messageCutoff();
        return rows.stream().filter(row -> !row.getSentAt().isBefore(cutoff)).toList();
    }

    private static RowKey key(MessageDO row) {
        return new RowKey(row.getConversationId(), row.getId());
    }

    private static List<RowKey> keys(List<MessageDO> rows) {
        return rows.stream().map(ConversationMessageRenderer::key).toList();
    }

    /** Each relation the rows need, one statement per relation; nothing is read for a relation no row needs. */
    private Reads read(long viewer, List<MessageDO> rows, boolean fresh, boolean personal, Collection<RowKey> turns) {
        Instant cutoff = db.messageCutoff();
        var normal = new ArrayList<RowKey>();
        var attachable = new ArrayList<RowKey>();
        var own = new ArrayList<RowKey>();
        var turnKeys = new LinkedHashSet<RowKey>();
        for (var row : rows) {
            var key = key(row);
            if (row.getTurnId() != null) {
                turnKeys.add(new RowKey(row.getConversationId(), row.getTurnId()));
            }
            if (row.getStatus() != MessageStatus.NORMAL) {
                continue;
            }
            normal.add(key);
            if (row.getKind() == MessageKind.USER && (!fresh || listsAttachments(row))) {
                attachable.add(key);
            }
            if (personal && !fresh && row.getSenderId() != null && row.getSenderId() == viewer) {
                own.add(key);
            }
        }

        var attachmentViews = new HashMap<RowKey, List<Map<String, Object>>>();
        if (!attachable.isEmpty()) {
            for (var reference : renders.listAttachments(attachable)) {
                attachmentViews
                        .computeIfAbsent(
                                new RowKey(reference.getConversationId(), reference.getMessageId()),
                                ignored -> new ArrayList<>())
                        .add(attachments.reference(reference));
            }
        }

        var quoteViews = personal && !normal.isEmpty()
                ? quotes(viewer, rows, normal, cutoff)
                : Map.<RowKey, List<Map<String, Object>>>of();

        var reactions = new HashMap<RowKey, List<MessageReactionDO>>();
        if (!fresh && !normal.isEmpty()) {
            for (var reaction : renders.listReactions(normal)) {
                reactions
                        .computeIfAbsent(
                                new RowKey(reaction.getConversationId(), reaction.getMessageId()),
                                ignored -> new ArrayList<>())
                        .add(reaction);
            }
        }

        var ownTurns = new HashMap<RowKey, List<Map<String, Object>>>();
        var requestedTurns = new HashMap<RowKey, Map<String, Object>>();
        if (!own.isEmpty() || !turns.isEmpty()) {
            var ownKeys = new HashSet<>(own);
            var requested = new HashSet<>(turns);
            for (var turn : renders.listTurnStates(viewer, own, turns, cutoff)) {
                var state = turnState(turn, viewer);
                var trigger = new RowKey(turn.getConversationId(), turn.getTriggerMessageId());
                if (ownKeys.contains(trigger)) {
                    ownTurns.computeIfAbsent(trigger, ignored -> new ArrayList<>())
                            .add(state);
                }
                var key = new RowKey(turn.getConversationId(), turn.getTurnId());
                if (requested.contains(key)) {
                    requestedTurns.put(key, state);
                }
            }
        }

        var thinking = new HashSet<RowKey>();
        if (!turnKeys.isEmpty()) {
            thinking.addAll(
                    renders.listThinking(turnKeys, Instant.now().minusSeconds(db.thinkingRetentionDays() * 86400L)));
        }
        return new Reads(attachmentViews, quoteViews, reactions, ownTurns, requestedTurns, thinking);
    }

    /** Each message's quotes in order; a message without quote rows falls back to its single quoted ID. */
    private Map<RowKey, List<Map<String, Object>>> quotes(
            long viewer, List<MessageDO> rows, List<RowKey> normal, Instant cutoff) {
        var sources = new LinkedHashMap<RowKey, List<Long>>();
        for (var quote : renders.listQuotes(normal)) {
            sources.computeIfAbsent(
                            new RowKey(quote.getConversationId(), quote.getMessageId()), ignored -> new ArrayList<>())
                    .add(quote.getSourceMessageId());
        }
        for (var row : rows) {
            if (row.getStatus() == MessageStatus.NORMAL
                    && row.getQuoteMessageId() != null
                    && !sources.containsKey(key(row))) {
                sources.put(key(row), List.of(row.getQuoteMessageId()));
            }
        }
        if (sources.isEmpty()) {
            return Map.of();
        }
        var sourceKeys = new LinkedHashSet<RowKey>();
        sources.forEach(
                (message, ids) -> ids.forEach(id -> sourceKeys.add(new RowKey(message.getConversationId(), id))));
        var live = new HashMap<RowKey, MessageDO>();
        for (var source : renders.listQuotable(viewer, sourceKeys, cutoff)) {
            live.put(key(source), source);
        }
        var views = new HashMap<RowKey, List<Map<String, Object>>>();
        sources.forEach((message, ids) -> views.put(
                message,
                ids.stream()
                        .map(id -> quoteView(id, live.get(new RowKey(message.getConversationId(), id))))
                        .toList()));
        return views;
    }

    private Map<String, Object> quoteView(long id, MessageDO source) {
        var quote = map("messageId", Long.toString(id), "available", false);
        if (source != null) {
            quote.putAll(map(
                    "available",
                    true,
                    "seq",
                    Long.toString(source.getSeq()),
                    "senderId",
                    Long.toString(source.getSenderId()),
                    "text",
                    preview(db.json.readTree(source.getContent()).path("text").asText(), 240)));
        }
        return quote;
    }

    /** The same view of a turn state that the turn queries return. */
    private Map<String, Object> turnState(AgentTurnDO turn, long viewer) {
        var value = map(
                "conversationId",
                Long.toString(turn.getConversationId()),
                "turnId",
                Long.toString(turn.getTurnId()),
                "agentId",
                Long.toString(turn.getAgentId()),
                "triggerMessageId",
                Long.toString(turn.getTriggerMessageId()),
                "state",
                turn.getState().value(),
                "stateVersion",
                turn.getStateVersion());
        if (Objects.equals(turn.getOwnerId(), viewer) && turn.getError() != null) {
            value.put("error", content(turn.getError()));
        }
        return value;
    }

    private boolean listsAttachments(MessageDO row) {
        return content(row.getContent()).get("attachments") instanceof List<?> list && !list.isEmpty();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> content(String value) {
        return db.json.readValue(value, Map.class);
    }

    private Map<String, Object> render(MessageDO row, long viewer, boolean fresh, boolean personal, Reads reads) {
        var key = key(row);
        var value = map(
                "id",
                Long.toString(row.getId()),
                "conversationId",
                Long.toString(row.getConversationId()),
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
            // Anyone who sees the reply may read its retained thinking.
            if (reads.thinking().contains(new RowKey(row.getConversationId(), row.getTurnId()))) {
                turn.put("hasThinking", true);
            }
            value.put("turn", turn);
        }
        if (row.getStatus() == MessageStatus.NORMAL) {
            var content = content(row.getContent());
            boolean attached = !fresh || content.get("attachments") instanceof List<?> list && !list.isEmpty();
            if (row.getKind() == MessageKind.USER) {
                content.put(
                        "attachments",
                        content.containsKey("record") || !attached
                                ? List.of()
                                : reads.attachments().getOrDefault(key, List.of()));
            }
            value.put("content", content);
            var quoted = personal ? reads.quotes().getOrDefault(key, List.of()) : List.<Map<String, Object>>of();
            if (!quoted.isEmpty()) {
                value.put("quotes", quoted);
                value.put("quote", quoted.getFirst());
            }
            var reactionViews = new LinkedHashMap<String, List<String>>();
            for (var reaction : reads.reactions().getOrDefault(key, List.of())) {
                reactionViews
                        .computeIfAbsent(reaction.getEmoji(), ignored -> new ArrayList<>())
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
                value.put("agentTurns", fresh ? List.of() : reads.ownTurns().getOrDefault(key, List.of()));
            }
        }
        return value;
    }

    /** What a page read before rendering, by message key (turn key for the turns). */
    private record Reads(
            Map<RowKey, List<Map<String, Object>>> attachments,
            Map<RowKey, List<Map<String, Object>>> quotes,
            Map<RowKey, List<MessageReactionDO>> reactions,
            Map<RowKey, List<Map<String, Object>>> ownTurns,
            Map<RowKey, Map<String, Object>> requestedTurns,
            Set<RowKey> thinking) {}
}
