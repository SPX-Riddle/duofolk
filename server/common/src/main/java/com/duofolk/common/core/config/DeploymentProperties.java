package com.duofolk.common.core.config;

import com.duofolk.common.core.protocol.ProtocolLimits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.nio.charset.StandardCharsets;

/** Environment-backed limits and secrets used by every service; defaults live only in application.yml. */
@Validated
@ConfigurationProperties(prefix = "duofolk")
public record DeploymentProperties(
        @NotBlank(message = "INTERNAL_SECRET must be set") String internalSecret,
        String internalSecretPrevious,
        String displayTimeZone,

        @NotNull @Min(1) @Max(ProtocolLimits.MAX_TEXT_CODE_POINTS) Integer maxTextCodePoints,

        @NotNull @Min(1) @Max(ProtocolLimits.MAX_FILE_BYTES) Integer maxFileBytes,
        @NotNull Integer webSyncIntervalSeconds,
        String basePath) {
    @Override
    public String toString() {
        return "DeploymentProperties[internalSecret=" + (internalSecret == null ? "unset" : "set") + "]";
    }

    public DeploymentConfig toConfig() {
        if (internalSecretPrevious != null
                && !internalSecretPrevious.isBlank()
                && internalSecretPrevious.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("INTERNAL_SECRET_PREVIOUS must be unset or at least 32 bytes");
        }
        return new DeploymentConfig(
                internalSecret, displayTimeZone, maxTextCodePoints, maxFileBytes, webSyncIntervalSeconds);
    }
}
