package com.duofolk.common.core.protocol;

/**
 * Hard ceilings of the platform protocol (see protocol/limits.json). Deployments may configure
 * lower effective values; clients never accept higher ones.
 */
public final class ProtocolLimits {
    private ProtocolLimits() {}

    public static final int MAX_FRAME_BYTES = 1_048_576;
    public static final int MAX_TEXT_CODE_POINTS = 16_000;
    public static final int MAX_ATTACHMENTS = 5;
    public static final int MAX_FULL_TEXT_ATTACHMENTS = 1;
    /** maxItems of quoteMessageIds in web/v1/send-message.schema.json. */
    public static final int MAX_QUOTES = 5;
    /** maximum of the avatar upload size in http/v1/account/avatar.schema.json. */
    public static final int MAX_AVATAR_BYTES = 20_971_520;

    public static final int MAX_FILE_BYTES = 20_971_520;
    // Five ordinary files plus one full-text file are allowed in a reply.
    public static final int MAX_TOTAL_ATTACHMENT_BYTES = (MAX_ATTACHMENTS + MAX_FULL_TEXT_ATTACHMENTS) * MAX_FILE_BYTES;
    public static final int TURN_OFFLINE_GRACE_SECONDS = 600;
    public static final int TURN_IDLE_TIMEOUT_SECONDS = 600;
    public static final int THINKING_MAX_BYTES = 65_536;
    public static final int HISTORY_MAX_ITEMS = 50;
    public static final int HISTORY_MAX_CODE_POINTS = 20_000;
    public static final int HISTORY_ITEM_MAX_CODE_POINTS = 1_000;
    public static final int WEB_SYNC_INTERVAL_MIN_SECONDS = 10;
    public static final int WEB_SYNC_INTERVAL_MAX_SECONDS = 300;
    /** maximum of unread in common/conversation-summary.schema.json and the read inbox event. */
    public static final int MAX_UNREAD = 100;
}
