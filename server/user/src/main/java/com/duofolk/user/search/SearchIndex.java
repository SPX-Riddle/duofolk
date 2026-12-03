package com.duofolk.user.search;

import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.TextQueryType;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import co.elastic.clients.elasticsearch.core.bulk.OperationType;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.search.SearchIndexes;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/**
 * The user search indices in Elasticsearch. Callers use the names in {@link UserSearch}; the configured prefix is
 * prepended here. Every failure is reported as search being unavailable.
 */
@Component
public class SearchIndex {
    /** A matching document: its ID and the sort values that continue the page after it. */
    public record Hit(String id, List<Object> sort) {}

    /** One document write of {@link #writeAll}: a document to store, or {@code null} to delete it. */
    public record Write(String index, String id, long version, Object document) {}

    private final SearchIndexes indexes;
    private final String prefix;

    public SearchIndex(SearchIndexes indexes, @Value("${duofolk.search-index-prefix:}") String prefix) {
        this.indexes = indexes;
        this.prefix = prefix;
    }

    public boolean exists(String index) {
        return indexes.exists(prefix + index);
    }

    public void create(String index) {
        indexes.create(
                prefix + index,
                m -> m.properties("id", p -> p.keyword(k -> k))
                        .properties("nickname", p -> p.text(t -> t.analyzer("standard")))
                        .properties("bio", p -> p.text(t -> t.analyzer("standard")))
                        .properties("type", p -> p.keyword(k -> k))
                        .properties("status", p -> p.keyword(k -> k)));
    }

    /**
     * Stores and deletes documents in one bulk request, each with its external version. A write that lost to a newer
     * version and the deletion of a missing document are ignored; any other failed item reports search as
     * unavailable, and the caller writes the whole page again.
     */
    public void writeAll(List<Write> writes) {
        if (writes.isEmpty()) {
            return;
        }
        var operations = writes.stream()
                .map(write -> BulkOperation.of(op -> write.document() == null
                        ? op.delete(d -> d.index(prefix + write.index())
                                .id(write.id())
                                .version(write.version())
                                .versionType(VersionType.ExternalGte))
                        : op.index(i -> i.index(prefix + write.index())
                                .id(write.id())
                                .version(write.version())
                                .versionType(VersionType.ExternalGte)
                                .document(write.document()))))
                .toList();
        var response = indexes.call(c -> c.bulk(b -> b.operations(operations)));
        if (response.errors() && response.items().stream().anyMatch(SearchIndex::failed)) {
            throw new ApiException(ErrorCode.UNAVAILABLE, "Search is temporarily unavailable");
        }
    }

    private static boolean failed(BulkResponseItem item) {
        boolean missing = item.status() == 404 && item.operationType() == OperationType.Delete;
        return item.error() != null && item.status() != 409 && !missing;
    }

    public void refresh(String index) {
        indexes.refresh(prefix + index);
    }

    public List<Hit> search(String index, String query, int size, List<Object> after) {
        var request = page(index, size, after)
                .query(q -> q.multiMatch(
                        m -> m.query(query).fields("nickname", "bio").type(TextQueryType.Phrase)));
        return hits(request.build());
    }

    public List<Hit> administrativeSearch(String query, String type, String status, int size, List<Object> after) {
        var filters = new ArrayList<Query>();
        if (type != null) {
            filters.add(Query.of(q -> q.term(t -> t.field("type").value(type))));
        }
        if (status != null) {
            filters.add(Query.of(q -> q.term(t -> t.field("status").value(status))));
        }
        var request = page(UserSearch.ADMIN_INDEX, size, after)
                .query(q -> q.bool(b -> b.must(
                                m -> m.matchPhrase(p -> p.field("nickname").query(query)))
                        .filter(filters)));
        return hits(request.build());
    }

    private SearchRequest.Builder page(String index, int size, List<Object> after) {
        var request = new SearchRequest.Builder()
                .index(prefix + index)
                .size(size)
                .sort(s -> s.score(score -> score.order(SortOrder.Desc)))
                .sort(s -> s.field(f -> f.field("id").order(SortOrder.Asc)));
        return SearchIndexes.after(request, after);
    }

    private List<Hit> hits(SearchRequest request) {
        return indexes.search(request, JsonNode.class, false).stream()
                .map(hit -> new Hit(hit.id(), SearchIndexes.sortValues(hit)))
                .toList();
    }
}
