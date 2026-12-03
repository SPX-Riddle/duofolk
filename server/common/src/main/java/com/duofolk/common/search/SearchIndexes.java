package com.duofolk.common.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch._types.mapping.TypeMapping;
import co.elastic.clients.elasticsearch.core.GetResponse;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.util.ObjectBuilder;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Elasticsearch operations shared by the services, on the client Spring Boot configures from
 * {@code spring.elasticsearch.*}. Every failure is reported as search being temporarily unavailable, so search
 * never takes the rest of a service down. Services keep their own mappings and queries.
 */
public class SearchIndexes {
    private static final String ALREADY_EXISTS = "resource_already_exists_exception";
    private static final String INDEX_NOT_FOUND = "index_not_found_exception";

    private final ElasticsearchClient client;

    public SearchIndexes(ElasticsearchClient client) {
        this.client = Objects.requireNonNull(client);
    }

    public boolean exists(String index) {
        return call(c -> c.indices().exists(e -> e.index(index)).value());
    }

    /** Creates the index; an index created at the same time by another replica is accepted. */
    public void create(String index, Function<TypeMapping.Builder, ObjectBuilder<TypeMapping>> mapping) {
        create(index, mapping, null);
    }

    /** Like {@link #create(String, Function)}, together with {@code alias} unless it is null. */
    public void create(String index, Function<TypeMapping.Builder, ObjectBuilder<TypeMapping>> mapping, String alias) {
        try {
            client.indices().create(c -> {
                c.index(index).mappings(mapping);
                return alias == null ? c : c.aliases(alias, a -> a);
            });
        } catch (ElasticsearchException failure) {
            if (!ALREADY_EXISTS.equals(failure.error().type())) {
                throw unavailable();
            }
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    public void refresh(String index) {
        call(c -> c.indices().refresh(r -> r.index(index)));
    }

    /** Deletes the index; a missing index is ignored. */
    public void deleteIndex(String index) {
        call(c -> c.indices().delete(d -> d.index(index)), 404);
    }

    /** Writes a document unless the stored one has a newer external version. */
    public void putVersioned(String index, String id, long version, Object document) {
        call(
                c -> c.index(i -> i.index(index)
                        .id(id)
                        .version(version)
                        .versionType(VersionType.ExternalGte)
                        .document(document)),
                409);
    }

    /** Deletes a document unless the stored one has a newer external version; a missing one is ignored. */
    public void deleteVersioned(String index, String id, long version) {
        call(c -> c.delete(d -> d.index(index).id(id).version(version).versionType(VersionType.ExternalGte)), 404, 409);
    }

    /** Reads a document: {@code null} when the index is missing, a response that is not found when the document is. */
    public <T> GetResponse<T> get(String index, String id, Class<T> type) {
        try {
            return client.get(g -> g.index(index).id(id), type);
        } catch (ElasticsearchException failure) {
            if (INDEX_NOT_FOUND.equals(failure.error().type())) {
                return null;
            }
            throw unavailable();
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    /** Runs a search; with {@code missingIsEmpty}, a missing index returns no hits. */
    public <T> List<Hit<T>> search(SearchRequest request, Class<T> type, boolean missingIsEmpty) {
        var response = missingIsEmpty ? call(c -> c.search(request, type), 404) : call(c -> c.search(request, type));
        return response == null ? List.of() : response.hits().hits();
    }

    /** Continues a sorted search after the sort values of the previous page's last hit. */
    public static SearchRequest.Builder after(SearchRequest.Builder request, List<Object> after) {
        if (after != null) {
            request.searchAfter(after.stream().map(FieldValue::of).toList());
        }
        return request;
    }

    /** The sort values that continue the page after this hit. */
    public static List<Object> sortValues(Hit<?> hit) {
        return hit.sort().stream().map(FieldValue::_get).toList();
    }

    /** Any other request; an error with one of the {@code ignoredStatuses} returns {@code null}. */
    public <T> T call(Call<T> call, int... ignoredStatuses) {
        try {
            return call.run(client);
        } catch (ElasticsearchException failure) {
            for (int status : ignoredStatuses) {
                if (failure.status() == status) {
                    return null;
                }
            }
            throw unavailable();
        } catch (IOException failure) {
            // Includes TransportException: the cluster could not be reached.
            throw unavailable();
        }
    }

    private static ApiException unavailable() {
        return new ApiException(ErrorCode.UNAVAILABLE, "Search is temporarily unavailable");
    }

    /** A request on the client. */
    @FunctionalInterface
    public interface Call<T> {
        T run(ElasticsearchClient client) throws IOException;
    }
}
