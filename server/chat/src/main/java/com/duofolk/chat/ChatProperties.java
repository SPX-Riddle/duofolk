package com.duofolk.chat;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Chat service settings ({@code duofolk.chat.*} in application.yml). */
@ConfigurationProperties("duofolk.chat")
public record ChatProperties(
        String wsHost,
        int wsPort,
        int maxConnections,
        int pingIntervalSeconds,
        int idleTimeoutSeconds,
        long turnIdleTimeoutSeconds,
        long offlineGraceSeconds,
        String connectorMinVersion,
        String connectorLatestVersion,
        int maxPendingRequests,
        String messageIndexPrefix,
        int recallSeconds,
        int ownerRecallSeconds,
        int maxGroupMembers,
        int messageRetentionYears,
        int thinkingRetentionDays,
        Attachment attachment) {
    public ChatProperties {
        // Turn timing limits from the protocol: at least one minute, at most one day.
        requireTurnSeconds(turnIdleTimeoutSeconds, "turn-idle-timeout-seconds");
        requireTurnSeconds(offlineGraceSeconds, "offline-grace-seconds");
        if (wsPort < 0
                || maxConnections < 1
                || maxPendingRequests < 1
                || pingIntervalSeconds < 1
                || idleTimeoutSeconds <= pingIntervalSeconds) {
            throw new IllegalArgumentException("Invalid duofolk.chat WebSocket settings");
        }
        require(recallSeconds, 1, 86_400, "recall-seconds");
        require(ownerRecallSeconds, recallSeconds, 604_800, "owner-recall-seconds");
        require(maxGroupMembers, 2, 500, "max-group-members");
        require(messageRetentionYears, 1, 10, "message-retention-years");
        require(thinkingRetentionDays, 1, 365, "thinking-retention-days");
        if (messageIndexPrefix == null || messageIndexPrefix.isBlank()) {
            throw new IllegalArgumentException("Invalid duofolk.chat.message-index-prefix");
        }
        if (attachment == null) {
            throw new IllegalArgumentException("Missing duofolk.chat.attachment");
        }
    }

    /** Attachment settings ({@code duofolk.chat.attachment.*}). */
    public record Attachment(int uploadRateLimit, int retentionDays, int uploadIntentHours, int downloadSeconds) {
        public Attachment {
            require(uploadRateLimit, 1, 1000, "attachment.upload-rate-limit");
            require(retentionDays, 1, 365, "attachment.retention-days");
            require(uploadIntentHours, 1, 168, "attachment.upload-intent-hours");
            require(downloadSeconds, 60, 3600, "attachment.download-seconds");
        }
    }

    private static void requireTurnSeconds(long value, String name) {
        if (value < 60 || value > 86_400) {
            throw new IllegalArgumentException("Invalid duofolk.chat." + name);
        }
    }

    private static void require(long value, long minimum, long maximum, String name) {
        if (value < minimum || value > maximum) {
            throw new IllegalArgumentException("Invalid duofolk.chat." + name);
        }
    }
}
