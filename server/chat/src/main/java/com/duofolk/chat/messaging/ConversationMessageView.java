package com.duofolk.chat.messaging;

import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.mapper.MessageDeletionMapper;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.mapper.MessageQuoteMapper;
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
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.preview;

/**
 * The message views the messaging services use: messages come from {@link ConversationMessageRenderer}; this class
 * adds the quotes of one delivery, resolved for all its receivers.
 */
@Service
public class ConversationMessageView {
    private final ConversationStore db;
    private final MessageMapper messages;
    private final MessageDeletionMapper deletions;
    private final MessageQuoteMapper quotes;
    private final ConversationMessageRenderer renderer;

    public ConversationMessageView(
            ConversationStore db,
            MessageMapper messages,
            MessageDeletionMapper deletions,
            MessageQuoteMapper quotes,
            ConversationMessageRenderer renderer) {
        this.db = db;
        this.messages = messages;
        this.deletions = deletions;
        this.quotes = quotes;
        this.renderer = renderer;
    }

    public Map<String, Object> message(long conversation, long viewer, long message) {
        return renderer.message(conversation, viewer, message);
    }

    /** See {@link ConversationMessageRenderer#views}. */
    public ConversationMessageRenderer.Views views(long viewer, Collection<RowKey> messages, Collection<RowKey> turns) {
        return renderer.views(viewer, messages, turns);
    }

    private Map<String, Object> available(MessageDO source) {
        return map(
                "available",
                true,
                "seq",
                Long.toString(source.getSeq()),
                "senderId",
                Long.toString(source.getSenderId()),
                "text",
                preview(db.json.readTree(source.getContent()).path("text").asText(), 240));
    }

    /**
     * The quotable sources a send already validated and read, carried to the message's first delivery so that it
     * need not read them back.
     */
    public record SentQuotes(List<Long> ids, List<MessageDO> rows) {
        public static final SentQuotes NONE = new SentQuotes(List.of(), List.of());
    }

    /**
     * The sources a message quotes, resolved for every receiver of one delivery. A first delivery takes the source
     * IDs and rows the send already read and only queries the receivers' deletions; a repeat reads the sources from
     * the database. Each receiver's availability then follows the conditions of {@code selectQuotable}.
     */
    public Quotes quotes(long conversation, MessageDO row, boolean fresh, Collection<Long> receivers, SentQuotes sent) {
        if (row.getStatus() != MessageStatus.NORMAL || fresh && row.getQuoteMessageId() == null) {
            return Quotes.NONE;
        }
        List<Long> ids = fresh ? sent.ids() : quotes.listSources(conversation, row.getId());
        if (!fresh && ids.isEmpty() && row.getQuoteMessageId() != null) {
            ids = List.of(row.getQuoteMessageId());
        }
        if (ids.isEmpty()) {
            return Quotes.NONE;
        }
        // The send checked kind, status, retention and its own deletions; receivers differ per member.
        var sources = fresh
                ? sources(conversation, sent.rows(), true, receivers)
                : sources(conversation, messages.listByIds(conversation, ids), false, receivers);
        return new Quotes(ids, sources);
    }

    /**
     * {@link #quotes} for messages of one conversation that were read back, such as those a recall changed: one
     * statement each for their quote rows, their sources and the receivers' deletions of the sources, however many
     * messages there are. By message ID; a message without quotes is absent.
     */
    public Map<Long, Quotes> quotes(long conversation, List<MessageDO> rows, Collection<Long> receivers) {
        var normal = rows.stream()
                .filter(row -> row.getStatus() == MessageStatus.NORMAL)
                .toList();
        if (normal.isEmpty()) {
            return Map.of();
        }
        var ids = new LinkedHashMap<Long, List<Long>>();
        for (var quote : quotes.listSourcesOf(
                conversation, normal.stream().map(MessageDO::getId).toList())) {
            ids.computeIfAbsent(quote.getMessageId(), ignored -> new ArrayList<>())
                    .add(quote.getSourceMessageId());
        }
        for (var row : normal) {
            if (!ids.containsKey(row.getId()) && row.getQuoteMessageId() != null) {
                ids.put(row.getId(), List.of(row.getQuoteMessageId()));
            }
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        var sourceIds = ids.values().stream().flatMap(List::stream).distinct().toList();
        var sources = sources(conversation, messages.listByIds(conversation, sourceIds), false, receivers);
        var result = new HashMap<Long, Quotes>();
        ids.forEach((message, quoted) -> result.put(message, new Quotes(quoted, sources)));
        return result;
    }

    /**
     * The quotable ones of these sources, with the receivers' deletions of them; {@code checked} sources were
     * validated by the send that read them.
     */
    private Sources sources(
            long conversation, Collection<MessageDO> candidates, boolean checked, Collection<Long> receivers) {
        Instant cutoff = db.messageCutoff();
        var live = new HashMap<Long, MessageDO>();
        var views = new HashMap<Long, Map<String, Object>>();
        for (MessageDO source : candidates) {
            if (checked
                    || source.getKind() == MessageKind.USER
                            && source.getStatus() == MessageStatus.NORMAL
                            && source.getSentAt().isAfter(cutoff)) {
                live.put(source.getId(), source);
                views.put(source.getId(), available(source));
            }
        }
        var deleted = new HashSet<List<Long>>();
        if (!live.isEmpty() && !receivers.isEmpty()) {
            for (var deletion : deletions.listDeletions(conversation, receivers, live.keySet())) {
                deleted.add(List.of(deletion.getUserId(), deletion.getMessageId()));
            }
        }
        return new Sources(live, views, deleted);
    }

    private record Sources(Map<Long, MessageDO> live, Map<Long, Map<String, Object>> views, Set<List<Long>> deleted) {}

    /** What {@link #quotes} read, so that each receiver's quotes come without another statement. */
    public static final class Quotes {
        static final Quotes NONE = new Quotes(List.of(), new Sources(Map.of(), Map.of(), Set.of()));

        private final List<Long> ids;
        private final Sources sources;

        private Quotes(List<Long> ids, Sources sources) {
            this.ids = ids;
            this.sources = sources;
        }

        /** The quotes as this visible member sees them, in the sender's order; empty without quotes. */
        public List<Map<String, Object>> of(ConversationMemberDO viewer) {
            var result = new ArrayList<Map<String, Object>>(ids.size());
            for (long id : ids) {
                var quote = map("messageId", Long.toString(id), "available", false);
                var source = sources.live().get(id);
                if (source != null
                        && source.getSeq() >= viewer.getVisibleFromSeq()
                        && !sources.deleted().contains(List.of(viewer.getUserId(), id))) {
                    quote.putAll(sources.views().get(id));
                }
                result.add(quote);
            }
            return result;
        }
    }
}
