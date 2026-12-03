package com.duofolk.gateway;

import io.netty.util.NetUtil;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.net.URI;
import java.util.Set;

@ConfigurationProperties("duofolk.gateway")
public record GatewayProperties(URI userUrl, URI chatUrl, URI publicBaseUrl, Set<String> trustedProxies, URI adminUrl) {
    public GatewayProperties(URI userUrl, URI chatUrl, URI publicBaseUrl, Set<String> trustedProxies) {
        this(userUrl, chatUrl, publicBaseUrl, trustedProxies, null);
    }

    @ConstructorBinding
    public GatewayProperties {
        checkUrl(userUrl, true);
        checkUrl(chatUrl, true);
        checkUrl(publicBaseUrl, false);
        if (adminUrl != null) {
            checkUrl(adminUrl, true);
        }
        trustedProxies = trustedProxies == null ? Set.of() : Set.copyOf(trustedProxies);
        if (trustedProxies.stream()
                .anyMatch(ip -> !NetUtil.isValidIpV4Address(ip) && !NetUtil.isValidIpV6Address(ip))) {
            throw new IllegalArgumentException("Trusted proxies must be explicit IP addresses");
        }
    }

    private static void checkUrl(URI url, boolean service) {
        if (url == null
                || !Set.of("http", "https").contains(url.getScheme())
                || url.getHost() == null
                || url.getUserInfo() != null
                || url.getQuery() != null
                || url.getFragment() != null
                || (service && !url.getPath().isEmpty() && !"/".equals(url.getPath()))) {
            throw new IllegalArgumentException("Gateway URLs must be absolute HTTP(S) URLs; service URLs have no path");
        }
    }
}
