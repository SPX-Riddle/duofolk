package com.duofolk.gateway;

import com.duofolk.common.core.config.DeploymentProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.config.HttpClientCustomizer;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.LinkedHashMap;

@Configuration
@EnableConfigurationProperties(GatewayProperties.class)
public class GatewayConfiguration {
    /** Applies to proxied HTTP routes and WebSocket routes. */
    @Bean
    HttpClientCustomizer serviceDns() {
        return ServiceDns::refreshing;
    }

    @Bean
    AuthenticationClient authenticationClient(
            WebClient.Builder builder,
            GatewayProperties properties,
            DeploymentProperties deployment,
            @Value("${duofolk.gateway.authentication-timeout}") Duration timeout) {
        var connector = new ReactorClientHttpConnector(ServiceDns.refreshing(HttpClient.create()));
        return new AuthenticationClient(
                builder.clientConnector(connector).build(),
                properties.userUrl(),
                properties.adminUrl(),
                deployment.basePath(),
                deployment.internalSecret(),
                timeout);
    }

    @Bean
    RouteLocator businessRoutes(RouteLocatorBuilder builder, GatewayRoutePolicy policy, GatewayProperties properties) {
        var routes = builder.routes();
        var services = new LinkedHashMap<String, URI>();
        services.put("user", properties.userUrl());
        services.put("chat", properties.chatUrl());
        if (properties.adminUrl() != null) {
            services.put("admin", properties.adminUrl());
        }
        for (var service : services.entrySet()) {
            routes.route(
                    service.getKey(),
                    route -> route.predicate(exchange -> policy.resolve(
                                            exchange.getRequest()
                                                    .getPath()
                                                    .pathWithinApplication()
                                                    .value(),
                                            exchange.getRequest().getMethod().name())
                                    .map(found -> found.service().equals(service.getKey()))
                                    .orElse(false))
                            .uri(service.getValue()));
        }
        return routes.build();
    }

    @Bean
    RouteLocator socketRoutes(
            RouteLocatorBuilder builder,
            @Value("${duofolk.gateway.chat-ws-host}") String host,
            @Value("${duofolk.gateway.chat-ws-port}") int port) {
        URI target;
        try {
            target = new URI("ws", null, host, port, null, null, null);
        } catch (URISyntaxException failure) {
            throw new IllegalArgumentException("Invalid chat WebSocket address", failure);
        }
        return builder.routes()
                .route(
                        "chat-websocket",
                        route -> route.predicate(
                                        exchange -> exchange.getRequest().getMethod() == HttpMethod.GET
                                                && socketPath(exchange.getRequest()
                                                        .getPath()
                                                        .pathWithinApplication()
                                                        .value()))
                                .uri(target))
                .build();
    }

    static boolean socketPath(String path) {
        return "/ws/agent/v1".equals(path) || "/ws/web/v1".equals(path);
    }
}
