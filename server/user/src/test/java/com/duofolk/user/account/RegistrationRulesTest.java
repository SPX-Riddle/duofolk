package com.duofolk.user.account;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegistrationRulesTest {
    @Test
    void normalizesEmailAndNickname() {
        assertEquals("user@example.com", RegistrationRules.normalizeEmail(" User@Example.com "));
        assertEquals("张三", RegistrationRules.normalizeNickname(" 张三 "));
    }

    @Test
    void rejectsInvalidInputs() {
        assertThrows(IllegalArgumentException.class, () -> RegistrationRules.normalizeEmail("bad"));
        assertThrows(IllegalArgumentException.class, () -> RegistrationRules.normalizeNickname("\n"));
        assertThrows(IllegalArgumentException.class, () -> RegistrationRules.validatePassword("short"));
    }

    @Test
    void userIdsStartAtFiveDigitsAndOnlyIncreaseByARandomStep() {
        var generator = new UserIdGenerator();
        long previous = generator.next();
        assertTrue(previous >= 10_004 && previous <= 10_019);
        for (int i = 0; i < 500; i++) {
            long next = generator.next();
            assertTrue(next - previous >= UserIdGenerator.MIN_STEP && next - previous <= UserIdGenerator.MAX_STEP);
            previous = next;
        }
        var counter = new AtomicLong(99_995);
        assertEquals(
                6,
                Long.toString(new UserIdGenerator(counter::addAndGet, new SecureRandom()).next())
                        .length(),
                "the range grows after five digits are used");
    }
}
