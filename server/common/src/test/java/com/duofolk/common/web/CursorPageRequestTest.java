package com.duofolk.common.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CursorPageRequestTest {
    @Test
    void boundsAndOpaqueCursorRoundTrip() {
        assertEquals(20, CursorPageRequest.of(null, null).limit());
        assertEquals("2026-11-01:901", CursorPageRequest.decode(CursorPageRequest.encode("2026-11-01:901")));
        assertThrows(IllegalArgumentException.class, () -> CursorPageRequest.of(null, 101));
        assertThrows(IllegalArgumentException.class, () -> CursorPageRequest.of("not+base64", 20));
        assertThrows(IllegalArgumentException.class, () -> CursorPageRequest.of("A".repeat(2049), 20));
    }
}
