package com.duofolk.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import reactor.netty.http.client.HttpClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Docker's embedded DNS answers with a 600-second TTL that the default resolver would keep. */
class ServiceDnsTest {
    @Test
    void proxiedRoutesRefreshServiceAddressesWithinSeconds() {
        try (var app = SpringApplication.run(
                GatewayApplication.class,
                "--server.port=0",
                "--spring.main.web-application-type=reactive",
                "--duofolk.internal-secret=gateway-test-internal-secret-0123456789",
                "--duofolk.gateway.user-url=http://127.0.0.1:1",
                "--duofolk.gateway.chat-ws-host=127.0.0.1",
                "--duofolk.gateway.chat-url=http://127.0.0.1:1",
                "--duofolk.gateway.public-base-url=https://example.org")) {
            var resolver = app.getBean(HttpClient.class).configuration().getNameResolverProvider();
            assertNotNull(resolver);
            assertEquals(ServiceDns.MAX_CACHE, resolver.cacheMaxTimeToLive());
            assertEquals(ServiceDns.NEGATIVE_CACHE, resolver.cacheNegativeTimeToLive());
            assertTrue(resolver.isRoundRobinSelection(), "each new connection picks one of a name's addresses");
        }
    }
}
