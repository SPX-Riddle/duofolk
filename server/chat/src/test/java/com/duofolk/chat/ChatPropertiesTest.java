package com.duofolk.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChatPropertiesTest {
    private static ChatProperties with(int maxGroupMembers, int retentionYears, int uploadLimit) {
        return new ChatProperties(
                "127.0.0.1",
                8090,
                30_000,
                30,
                75,
                600,
                600,
                "0.0.0",
                "0.0.0",
                128,
                "duofolk-message-v1-",
                120,
                86_400,
                maxGroupMembers,
                retentionYears,
                30,
                new ChatProperties.Attachment(uploadLimit, 7, 24, 3600));
    }

    @Test
    void acceptsTheSmallestLimitsTestsAndDeploymentsUse() {
        assertDoesNotThrow(() -> with(2, 10, 1));
        assertDoesNotThrow(() -> TestSettings.chat());
    }

    @Test
    void rejectsLimitsOutsideTheirRanges() {
        assertThrows(IllegalArgumentException.class, () -> with(1, 1, 30));
        assertThrows(IllegalArgumentException.class, () -> with(501, 1, 30));
        assertThrows(IllegalArgumentException.class, () -> with(500, 11, 30));
        assertThrows(IllegalArgumentException.class, () -> with(500, 1, 1001));
    }
}
