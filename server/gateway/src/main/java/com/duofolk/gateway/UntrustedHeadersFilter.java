package com.duofolk.gateway;

import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Locale;

@Component
public class UntrustedHeadersFilter implements WebFilter, Ordered {
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (path.equals("/internal") || path.startsWith("/internal/")) {
            exchange.getResponse().setStatusCode(HttpStatus.NOT_FOUND);
            return exchange.getResponse().setComplete();
        }
        var clean = exchange.getRequest()
                .mutate()
                .headers(headers -> {
                    new ArrayList<>(headers.headerNames()).forEach(name -> {
                        String lower = name.toLowerCase(Locale.ROOT);
                        if (lower.startsWith("x-auth-") || lower.startsWith("x-internal-")) {
                            headers.remove(name);
                        }
                    });
                })
                .build();
        return chain.filter(exchange.mutate().request(clean).build());
    }
}
