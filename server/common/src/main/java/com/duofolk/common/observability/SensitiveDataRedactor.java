package com.duofolk.common.observability;

import com.duofolk.common.core.protocol.Product;

import java.util.regex.Pattern;

public final class SensitiveDataRedactor {
    private static final Pattern TOKEN = Pattern.compile("\\b(?:"
            + Pattern.quote(Product.AGENT_TOKEN_PREFIX) + "|"
            + Pattern.quote(Product.CONNECTOR_TOKEN_PREFIX) + "|"
            + Pattern.quote(Product.TICKET_PREFIX) + ")[A-Za-z0-9_-]+\\b");
    private static final Pattern CODE = Pattern.compile("(?<!\\d)\\d{6}(?!\\d)");
    private static final Pattern NAMED_SECRET =
            Pattern.compile("(?i)([\"']?\\b(?:sid|session|sessionId|password|oldPassword|newPassword"
                    + "|credential|internalSecret|internal_secret)"
                    + "[\"']?\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|[^\\s;,}\\]]+)");
    private static final Pattern AUTHORIZATION =
            Pattern.compile("(?i)(\\bauthorization[\"']?\\s*[:=]\\s*[\"']?(?:Bearer|Basic)\\s+)[^\\s\"';,}\\]]+");

    private SensitiveDataRedactor() {}

    public static String redact(String value) {
        String result = redactSecrets(value);
        return result == null ? null : CODE.matcher(result).replaceAll("[REDACTED_CODE]");
    }

    static String redactSecrets(String value) {
        if (value == null) {
            return null;
        }
        String result = NAMED_SECRET.matcher(value).replaceAll("$1[REDACTED_SECRET]");
        result = AUTHORIZATION.matcher(result).replaceAll("$1[REDACTED_SECRET]");
        return TOKEN.matcher(result).replaceAll("[REDACTED_TOKEN]");
    }

    public static String redactField(String key, Object value) {
        if (key.matches("(?i)(sid|session|sessionId|password|oldPassword|newPassword|credential"
                + "|internalSecret|internal_secret|authorization|cookie|set-cookie)")) {
            return "[REDACTED_SECRET]";
        }
        return redact(String.valueOf(value));
    }
}
