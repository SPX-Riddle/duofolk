package com.duofolk.common.core.config;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.util.Map;

/**
 * Derives {@code BASE_PATH} from {@code PUBLIC_BASE_URL} when {@code duofolk.base-path-from-public-url}
 * is true (application-prod.yml), so a deployment configures its public address once.
 */
public final class PublicUrlBasePath implements EnvironmentPostProcessor, Ordered {
    static final String ENABLED = "duofolk.base-path-from-public-url";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.getProperty(ENABLED, Boolean.class, false)) {
            return;
        }
        String derived = basePath(environment.getProperty("PUBLIC_BASE_URL"));
        String configured = environment.getProperty("BASE_PATH");
        if (configured != null && !configured.isEmpty() && !configured.equals(derived)) {
            throw new IllegalStateException("BASE_PATH must match the path in PUBLIC_BASE_URL");
        }
        environment
                .getPropertySources()
                .addLast(new MapPropertySource("publicUrlBasePath", Map.of("BASE_PATH", derived)));
    }

    /** Returns the path prefix of the public URL without a trailing slash, or an empty string. */
    static String basePath(String publicBaseUrl) {
        if (publicBaseUrl == null || publicBaseUrl.isBlank()) {
            throw new IllegalStateException("PUBLIC_BASE_URL must be set to the externally reachable instance URL");
        }
        URI url;
        try {
            url = URI.create(publicBaseUrl);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("Invalid PUBLIC_BASE_URL", invalid);
        }
        if (!"http".equals(url.getScheme()) && !"https".equals(url.getScheme())) {
            throw new IllegalStateException("PUBLIC_BASE_URL must use http or https");
        }
        if (url.getHost() == null
                || url.getUserInfo() != null
                || url.getRawQuery() != null
                || url.getRawFragment() != null) {
            throw new IllegalStateException("Invalid PUBLIC_BASE_URL host");
        }
        String path = url.getRawPath() == null ? "" : url.getRawPath().replaceAll("/+$", "");
        if (!path.matches("(/[A-Za-z0-9_-]+)*")) {
            throw new IllegalStateException("Invalid PUBLIC_BASE_URL path prefix");
        }
        return path;
    }

    // After config data so application-prod.yml can enable it.
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
