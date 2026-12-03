package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AvatarServiceTest {
    private static byte[] bytes(int... values) {
        var result = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            result[i] = (byte) values[i];
        }
        return result;
    }

    @Test
    void identifiesPngJpegAndWebpBySignatureAndRejectsEverythingElse() {
        assertEquals("png", AvatarService.format(bytes(0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0)));
        assertEquals("jpg", AvatarService.format(bytes(0xff, 0xd8, 0xff, 0xe0)));
        assertEquals("webp", AvatarService.format(bytes('R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P')));
        for (byte[] invalid : new byte[][] {
            "<svg onload='bad'/>".getBytes(),
            "GIF89a".getBytes(),
            bytes('R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E'),
            new byte[0]
        }) {
            assertThrows(ApiException.class, () -> AvatarService.format(invalid));
        }
    }

    @Test
    void acceptsAnyImageUpToTwentyMebibytesWithoutDecodingIt() {
        var large = new byte[AvatarService.MAX_BYTES];
        large[0] = (byte) 0xff;
        large[1] = (byte) 0xd8;
        large[2] = (byte) 0xff;
        assertEquals("jpg", AvatarService.format(large));
        var oversized = Arrays.copyOf(large, AvatarService.MAX_BYTES + 1);
        assertThrows(ApiException.class, () -> AvatarService.format(oversized));
    }

    @Test
    void servesEachFormatWithItsContentType() {
        assertEquals("image/png", AvatarService.contentType("a.png"));
        assertEquals("image/jpeg", AvatarService.contentType("a.jpg"));
        assertEquals("image/webp", AvatarService.contentType("a.webp"));
    }
}
