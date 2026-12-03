package com.duofolk.common.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/** Provides {@link SearchIndexes} on the client from Spring Boot's Elasticsearch auto-configuration. */
@AutoConfiguration(
        afterName = "org.springframework.boot.elasticsearch.autoconfigure.ElasticsearchClientAutoConfiguration")
@ConditionalOnClass(ElasticsearchClient.class)
public class SearchConfiguration {
    @Bean
    @ConditionalOnBean(ElasticsearchClient.class)
    @ConditionalOnMissingBean
    SearchIndexes searchIndexes(ElasticsearchClient client) {
        return new SearchIndexes(client);
    }
}
