package com.duofolk.common.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Timeouts of service-to-service HTTP calls ({@code duofolk.internal-http.*}). */
@ConfigurationProperties("duofolk.internal-http")
public record InternalHttpProperties(Duration connectTimeout, Duration readTimeout) {
    public InternalHttpProperties {
        if (connectTimeout == null || readTimeout == null || connectTimeout.isNegative() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("duofolk.internal-http timeouts must be set");
        }
    }
}
