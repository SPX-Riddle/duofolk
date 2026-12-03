package com.duofolk.common.test;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.Jackson3JsonpMapper;
import co.elastic.clients.transport.rest5_client.Rest5ClientTransport;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import com.duofolk.common.core.JacksonDefaults;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.message.BasicHeader;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** An Elasticsearch client like the one Spring Boot configures, for tests without a Spring context. */
public final class TestElasticsearch {
    private TestElasticsearch() {}

    public static ElasticsearchClient client(String url) {
        return client(url, null, null);
    }

    /** A blank {@code user} connects without authentication. */
    public static ElasticsearchClient client(String url, String user, String password) {
        var builder = Rest5Client.builder(URI.create(url));
        if (user != null && !user.isBlank()) {
            String credentials = user + ":" + (password == null ? "" : password);
            builder.setDefaultHeaders(new Header[] {
                new BasicHeader(
                        HttpHeaders.AUTHORIZATION,
                        "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)))
            });
        }
        var transport = new Rest5ClientTransport(builder.build(), new Jackson3JsonpMapper(JacksonDefaults.mapper()));
        return new ElasticsearchClient(transport);
    }
}
