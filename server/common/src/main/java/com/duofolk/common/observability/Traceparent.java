package com.duofolk.common.observability;

import java.util.regex.Pattern;

public record Traceparent(String value) {
    private static final Pattern FORMAT = Pattern.compile("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");

    public Traceparent {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid W3C traceparent");
        }
    }
}
