package com.duofolk.common.core.config;

import com.duofolk.common.core.protocol.ProtocolLimits;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;

public record DeploymentConfig(
        String internalSecret,
        String displayTimeZone,
        int maxTextCodePoints,
        int maxFileBytes,
        int webSyncIntervalSeconds) {
    public DeploymentConfig {
        if (internalSecret == null || internalSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("INTERNAL_SECRET must be set to at least 32 bytes");
        }
        if (displayTimeZone == null || displayTimeZone.isBlank()) {
            throw new IllegalArgumentException("DISPLAY_TIME_ZONE must be set");
        }
        try {
            ZoneId.of(displayTimeZone);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("DISPLAY_TIME_ZONE must be a valid IANA zone", e);
        }
        if (maxTextCodePoints < 1 || maxTextCodePoints > ProtocolLimits.MAX_TEXT_CODE_POINTS) {
            throw new IllegalArgumentException("MAX_TEXT_CODE_POINTS must be 1..16000");
        }
        if (maxFileBytes < 1 || maxFileBytes > ProtocolLimits.MAX_FILE_BYTES) {
            throw new IllegalArgumentException("MAX_FILE_BYTES must be 1..20971520");
        }
        if (webSyncIntervalSeconds < ProtocolLimits.WEB_SYNC_INTERVAL_MIN_SECONDS
                || webSyncIntervalSeconds > ProtocolLimits.WEB_SYNC_INTERVAL_MAX_SECONDS) {
            throw new IllegalArgumentException("WEB_SYNC_INTERVAL_SECONDS must be 10..300");
        }
    }

    @Override
    public String toString() {
        return "DeploymentConfig[internalSecret=set, displayTimeZone=" + displayTimeZone + "]";
    }
}
