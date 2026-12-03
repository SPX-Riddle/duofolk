package com.duofolk.gateway;

import reactor.netty.http.client.HttpClient;

import java.time.Duration;

/**
 * Backend services are found by DNS name. Reactor Netty otherwise caches an answer for its
 * full TTL (600 seconds from Docker's embedded DNS), so a recreated container with a new
 * address stays unreachable for minutes. A short cache lets the next lookup find it.
 * A name with an address per replica (several containers of one Compose service, a headless
 * Kubernetes service) would otherwise send every new connection to the first address of the
 * cached answer: one replica got all the web sockets opened within a cache period. Each new
 * connection now picks one of the addresses, so web sockets and pooled HTTP connections
 * spread over the replicas; an open connection stays where it is.
 */
final class ServiceDns {
    static final Duration MAX_CACHE = Duration.ofSeconds(10);
    static final Duration NEGATIVE_CACHE = Duration.ofSeconds(1);

    private ServiceDns() {}

    static HttpClient refreshing(HttpClient client) {
        return client.resolver(spec -> spec.cacheMaxTimeToLive(MAX_CACHE)
                .cacheNegativeTimeToLive(NEGATIVE_CACHE)
                .roundRobinSelection(true));
    }
}
