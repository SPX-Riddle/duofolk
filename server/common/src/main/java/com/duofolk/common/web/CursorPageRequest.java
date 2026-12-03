package com.duofolk.common.web;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

public record CursorPageRequest(String cursor, int limit) {
    public CursorPageRequest {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be 1..100");
        }
        if (cursor != null) {
            decode(cursor);
        }
    }

    public static CursorPageRequest of(String cursor, Integer limit) {
        return new CursorPageRequest(cursor, limit == null ? 20 : limit);
    }

    public static String encode(String sortKey) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sortKey.getBytes(StandardCharsets.UTF_8));
    }

    public static String decode(String cursor) {
        if (cursor.length() > 2048 || !cursor.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid cursor");
        }
        byte[] decoded = Base64.getUrlDecoder().decode(cursor);
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(cursor)) {
            throw new IllegalArgumentException("Invalid cursor encoding");
        }
        return new String(decoded, StandardCharsets.UTF_8);
    }
}
