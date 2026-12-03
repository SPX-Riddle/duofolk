package com.duofolk.common.test;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.cat.indices.IndicesRecord;
import org.testcontainers.elasticsearch.ElasticsearchContainer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The Elasticsearch cluster of one test: a container, or the shared cluster named by {@code DUOFOLK_IT_ES_URL}. A
 * test names every index it creates with {@link #prefix()}; closing deletes those indices and nothing else.
 */
public final class TestSearchCluster implements AutoCloseable {
    private final ElasticsearchContainer container;
    private final String url;
    private final String user;
    private final String password;
    private final String prefix;
    private ElasticsearchClient client;

    private TestSearchCluster(ElasticsearchContainer container, String url, String user, String password) {
        this.container = container;
        this.url = url;
        this.user = user;
        this.password = password;
        var random = new byte[4];
        ThreadLocalRandom.current().nextBytes(random);
        this.prefix = "it-" + HexFormat.of().formatHex(random) + "-";
    }

    static TestSearchCluster shared(String url, String user, String password) {
        return new TestSearchCluster(null, url, user, password);
    }

    static TestSearchCluster started(ElasticsearchContainer container) {
        container.start();
        return new TestSearchCluster(container, "http://" + container.getHttpHostAddress(), null, null);
    }

    /** Starts every index name of this test, so tests sharing a cluster never see each other's indices. */
    public String prefix() {
        return prefix;
    }

    public synchronized ElasticsearchClient client() {
        if (client == null) {
            client = TestElasticsearch.client(url, user, password);
        }
        return client;
    }

    @Override
    public void close() {
        try (var transport = client()._transport()) {
            if (container == null) {
                deleteOwnIndices();
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            if (container != null) {
                container.stop();
            }
        }
    }

    /** Clusters refuse wildcard deletes by default, so every index is deleted by its own name. */
    private void deleteOwnIndices() throws IOException {
        for (String name : ownIndices()) {
            if (!name.startsWith(prefix)) {
                throw new IllegalStateException("Refusing to delete an index of another test");
            }
            client().indices().delete(d -> d.index(name));
        }
    }

    private List<String> ownIndices() throws IOException {
        return client().cat().indices(i -> i.index(prefix + "*")).indices().stream()
                .map(IndicesRecord::index)
                .toList();
    }
}
