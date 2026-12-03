package com.duofolk.common.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** S3-compatible object storage settings ({@code duofolk.s3.*}). */
@ConfigurationProperties("duofolk.s3")
public record S3Properties(
        String endpoint,
        String region,
        String accessKey,
        String secretKey,
        String bucket,
        Duration connectTimeout,
        Duration socketTimeout,
        Duration apiCallTimeout) {
    public String requiredEndpoint() {
        return required(endpoint, "endpoint");
    }

    public String requiredAccessKey() {
        return required(accessKey, "access-key");
    }

    public String requiredSecretKey() {
        return required(secretKey, "secret-key");
    }

    public String requiredBucket() {
        return required(bucket, "bucket");
    }

    public String requiredRegion() {
        return required(region, "region");
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("duofolk.s3." + name + " must be set");
        }
        return value;
    }

    @Override
    public String toString() {
        return "S3Properties[endpoint=" + endpoint + ", region=" + region + ", bucket=" + bucket + "]";
    }
}
