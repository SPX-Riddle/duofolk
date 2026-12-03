package com.duofolk.common.core;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Locale;

public final class UtcTimestamp {
    public static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);

    private UtcTimestamp() {}

    public static String format(Instant instant) {
        return FORMATTER.format(instant.atOffset(ZoneOffset.UTC));
    }

    public static Instant parse(String value) {
        try {
            return LocalDateTime.parse(value, FORMATTER).toInstant(ZoneOffset.UTC);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("timestamp must be UTC yyyy-MM-dd HH:mm:ss", e);
        }
    }
}
