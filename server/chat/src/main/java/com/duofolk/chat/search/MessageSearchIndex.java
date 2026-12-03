package com.duofolk.chat.search;

import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.cat.indices.IndicesRecord;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import com.duofolk.common.core.UtcTimestamp;
import com.duofolk.common.search.SearchIndexes;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.duofolk.chat.messaging.ChatValues.map;

/**
 * Monthly message indices in Elasticsearch. Every failure is reported as search being unavailable.
 *
 * <p>Documents are written through a per-index alias with {@code require_alias}, because Elasticsearch creates a
 * missing index on the first write by default: a lost index would come back empty, with guessed mappings, and look
 * healthy. Only {@link #ensure} creates indices and aliases.
 */
@Component
public class MessageSearchIndex {
    /** A matching message and the sort values that continue the page after it. */
    public record Hit(long conversationId, long messageId, List<Object> sort) {}

    /**
     * How far an index has been written: every index task whose {@code next_attempt_at} is at or before
     * {@code position} and that is completed in the database is in the index. The task is the latest one written
     * with it, at that task version, so a database restored from before that write can be recognized.
     */
    public record Watermark(Instant position, long conversationId, long messageId, long version) {
        /** The watermark of a new, empty index. */
        public static final Watermark EMPTY = new Watermark(Instant.EPOCH, 0, 0, 0);
    }

    /** Whether a monthly index exists, and its watermark when it has one. */
    public record State(boolean exists, Watermark watermark) {}

    private static final String WATERMARK = "watermark";

    private final SearchIndexes indexes;
    private final String indexPrefix;

    public MessageSearchIndex(
            SearchIndexes indexes, @Value("${duofolk.chat.message-index-prefix}") String indexPrefix) {
        this.indexes = indexes;
        this.indexPrefix = indexPrefix;
    }

    private String prefix() {
        String p = indexPrefix;
        if (p == null || !p.matches("[a-z][a-z0-9-]{0,80}")) {
            throw new IllegalArgumentException("Invalid message index prefix");
        }
        return p;
    }

    public String index(Instant sent) {
        return prefix() + sent.atZone(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy-MM"));
    }

    public YearMonth month(String name) {
        if (!name.startsWith(prefix())) {
            return null;
        }
        try {
            return YearMonth.parse(name.substring(prefix().length()));
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    private static String writer(String index) {
        return index + "-writer";
    }

    public boolean exists(String index) {
        return indexes.exists(index);
    }

    public State state(String index) {
        var response = indexes.get(index, WATERMARK, JsonNode.class);
        if (response == null) {
            return new State(false, null);
        }
        if (!response.found() || response.source() == null) {
            return new State(true, null);
        }
        var source = response.source();
        return new State(
                true,
                new Watermark(
                        Instant.ofEpochMilli(source.path("watermark").asLong()),
                        source.path("watermarkConversationId").asLong(),
                        source.path("watermarkMessageId").asLong(),
                        source.path("watermarkVersion").asLong()));
    }

    /** {@link #state} of each of these indices, read with one request. */
    public Map<String, State> states(List<String> names) {
        var result = new LinkedHashMap<String, State>();
        if (names.isEmpty()) {
            return result;
        }
        var response = indexes.call(c -> c.mget(
                m -> {
                    names.forEach(name -> m.docs(d -> d.index(name).id(WATERMARK)));
                    return m;
                },
                JsonNode.class));
        var docs = response.docs();
        for (int i = 0; i < names.size(); i++) {
            var item = docs.get(i);
            if (item.isFailure()) {
                if (!"index_not_found_exception".equals(item.failure().error().type())) {
                    throw new IllegalStateException("Search watermark not read: "
                            + item.failure().error().type());
                }
                result.put(names.get(i), new State(false, null));
            } else {
                var found = item.result();
                result.put(names.get(i), state(found.found() ? found.source() : null));
            }
        }
        return result;
    }

    private static State state(JsonNode source) {
        if (source == null) {
            return new State(true, null);
        }
        return new State(
                true,
                new Watermark(
                        Instant.ofEpochMilli(source.path("watermark").asLong()),
                        source.path("watermarkConversationId").asLong(),
                        source.path("watermarkMessageId").asLong(),
                        source.path("watermarkVersion").asLong()));
    }

    /**
     * Creates the index with its write alias and an {@link Watermark#EMPTY} watermark, or adds the alias to an
     * index created before aliases were used. Returns whether the index was created.
     */
    public boolean ensure(String index) {
        if (exists(index)) {
            if (!indexes.call(c -> c.indices().existsAlias(a -> a.index(index).name(writer(index))))
                    .value()) {
                indexes.call(c -> c.indices().putAlias(a -> a.index(index).name(writer(index))));
            }
            return false;
        }
        indexes.create(
                index,
                m -> m.properties("body", p -> p.text(t -> t))
                        .properties("conversationId", p -> p.keyword(k -> k))
                        .properties("messageId", p -> p.keyword(k -> k))
                        .properties("sentAt", p -> p.keyword(k -> k))
                        .properties("viewers", p -> p.keyword(k -> k))
                        .properties("deleted", p -> p.boolean_(b -> b))
                        .properties("watermark", p -> p.long_(l -> l))
                        .properties("watermarkConversationId", p -> p.long_(l -> l))
                        .properties("watermarkMessageId", p -> p.long_(l -> l))
                        .properties("watermarkVersion", p -> p.long_(l -> l)),
                writer(index));
        advance(List.of(index), Watermark.EMPTY);
        return true;
    }

    /**
     * Raises the watermark of every index to {@code mark}; a lower one stored meanwhile by another replica is
     * replaced, a higher one is kept. An index deleted meanwhile is skipped: the next rebuild check finds it.
     */
    public void advance(Collection<String> indices, Watermark mark) {
        if (indices.isEmpty()) {
            return;
        }
        var document = map(
                "watermark",
                mark.position().toEpochMilli(),
                "watermarkConversationId",
                mark.conversationId(),
                "watermarkMessageId",
                mark.messageId(),
                "watermarkVersion",
                mark.version());
        var response = indexes.call(c -> c.bulk(b -> {
            b.requireAlias(true);
            for (String index : indices) {
                b.operations(o -> o.index(i -> i.index(writer(index))
                        .id(WATERMARK)
                        .version(mark.position().toEpochMilli())
                        .versionType(VersionType.ExternalGte)
                        .document(document)));
            }
            return b;
        }));
        for (var item : response.items()) {
            if (item.error() != null && item.status() != 404 && item.status() != 409) {
                throw new IllegalStateException(
                        "Search watermark not stored: " + item.error().type());
            }
        }
    }

    /** A message as its monthly index holds it, at the version of its index task. */
    public record Document(
            String index,
            long conversationId,
            long messageId,
            long version,
            Instant sent,
            String body,
            boolean deleted,
            List<String> viewers) {}

    /** A document with an older external version than the stored one is ignored; a missing index is a failure. */
    public void write(
            String index,
            long conversation,
            long message,
            long version,
            Instant sent,
            String text,
            boolean deleted,
            List<String> viewers) {
        var failed =
                writeAll(List.of(new Document(index, conversation, message, version, sent, text, deleted, viewers)));
        if (!failed.isEmpty()) {
            throw new IllegalStateException("Search document not stored");
        }
    }

    /**
     * Writes the documents with one bulk request and returns those not stored, such as one whose index is missing;
     * a document older than the stored one is ignored, not failed. A failed request throws.
     */
    public List<Document> writeAll(List<Document> documents) {
        if (documents.isEmpty()) {
            return List.of();
        }
        var response = indexes.call(c -> c.bulk(b -> {
            b.requireAlias(true);
            for (var d : documents) {
                var source = map(
                        "conversationId",
                        Long.toString(d.conversationId()),
                        "messageId",
                        Long.toString(d.messageId()),
                        "sentAt",
                        UtcTimestamp.format(d.sent()),
                        "body",
                        d.body(),
                        "deleted",
                        d.deleted(),
                        "viewers",
                        d.viewers());
                b.operations(o -> o.index(i -> i.index(writer(d.index()))
                        .id(d.conversationId() + "-" + d.messageId())
                        .version(d.version())
                        .versionType(VersionType.ExternalGte)
                        .document(source)));
            }
            return b;
        }));
        var failed = new ArrayList<Document>();
        var items = response.items();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).error() != null && items.get(i).status() != 409) {
                failed.add(documents.get(i));
            }
        }
        return failed;
    }

    public List<Hit> search(String q, long viewer, String conversation, List<Object> after, int limit) {
        var filters = new ArrayList<Query>();
        filters.add(Query.of(f -> f.term(t -> t.field("deleted").value(false))));
        filters.add(Query.of(f -> f.term(t -> t.field("viewers").value(Long.toString(viewer)))));
        if (conversation != null) {
            filters.add(Query.of(f -> f.term(t -> t.field("conversationId").value(conversation))));
        }
        var request = new SearchRequest.Builder()
                .index(prefix() + "*")
                .size(limit)
                .query(query -> query.bool(b -> b.filter(filters)
                        .must(m -> m.matchPhrase(p -> p.field("body").query(q)))))
                .sort(s -> s.field(f -> f.field("sentAt").order(SortOrder.Desc)))
                .sort(s -> s.field(f -> f.field("conversationId").order(SortOrder.Asc)))
                .sort(s -> s.field(f -> f.field("messageId").order(SortOrder.Asc)))
                .trackTotalHits(t -> t.enabled(false));
        SearchIndexes.after(request, after);
        return indexes.search(request.build(), JsonNode.class, true).stream()
                .map(hit -> new Hit(
                        Long.parseLong(hit.source().path("conversationId").asText()),
                        Long.parseLong(hit.source().path("messageId").asText()),
                        SearchIndexes.sortValues(hit)))
                .toList();
    }

    public Set<String> indices() {
        var response = indexes.call(c -> c.cat().indices(i -> i.index(prefix() + "*")), 404);
        if (response == null) {
            return Set.of();
        }
        return response.indices().stream().map(IndicesRecord::index).collect(Collectors.toSet());
    }

    public void delete(String index) {
        if (!index.startsWith(prefix())) {
            throw new IllegalArgumentException("Invalid index");
        }
        indexes.deleteIndex(index);
    }
}
