package com.duofolk.common.search;

import co.elastic.clients.elasticsearch.core.SearchRequest;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestElasticsearch;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchIndexesIT {
    @Test
    void concurrentCreationOlderVersionsAndMissingIndicesAreNotFailures() {
        try (var es = IntegrationContainers.elasticsearch()) {
            var indexes = new SearchIndexes(es.client());
            String items = es.prefix() + "items";
            String absent = es.prefix() + "absent";
            indexes.create(items, m -> m.properties("name", p -> p.keyword(k -> k)));
            indexes.create(items, m -> m.properties("name", p -> p.keyword(k -> k)));
            indexes.putVersioned(items, "1", 2, Map.of("name", "new"));
            indexes.putVersioned(items, "1", 1, Map.of("name", "old"));
            indexes.refresh(items);
            var hits = indexes.search(SearchRequest.of(s -> s.index(items)), JsonNode.class, false);
            assertEquals("new", hits.getFirst().source().path("name").asText());
            indexes.deleteVersioned(items, "1", 1);
            indexes.deleteVersioned(absent, "1", 1);
            assertTrue(indexes.search(SearchRequest.of(s -> s.index(absent)), JsonNode.class, true)
                    .isEmpty());
            indexes.deleteIndex(absent);
        }
    }

    @Test
    void anUnreachableClusterIsReportedAsSearchUnavailable() {
        var indexes = new SearchIndexes(TestElasticsearch.client("http://127.0.0.1:1"));
        var failure = assertThrows(ApiException.class, () -> indexes.exists("items"));
        assertEquals(ErrorCode.UNAVAILABLE, failure.error());
    }
}
