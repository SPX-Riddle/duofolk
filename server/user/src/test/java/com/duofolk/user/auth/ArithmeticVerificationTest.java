package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArithmeticVerificationTest {
    private final Map<String, String> values = new HashMap<>();
    private final ArithmeticVerification.ChallengeStore store = new ArithmeticVerification.ChallengeStore() {
        @Override
        public void put(String id, String value, Duration lifetime) {
            values.put(id, value);
        }

        @Override
        public String take(String id) {
            return values.remove(id);
        }
    };

    private static int code(Runnable action) {
        return assertThrows(ApiException.class, action::run).error().code();
    }

    @Test
    void correctAnswerIsAcceptedOnceAndNeverReturnedToTheClient() throws Exception {
        var verification = new ArithmeticVerification(store, true, Duration.ofMinutes(2));
        var issued = verification.issue("emailCode");
        var challenge = issued.challenge();
        assertEquals(120, challenge.expiresInSeconds());
        var image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(challenge.image())));
        assertEquals(ChallengeImage.WIDTH, image.getWidth());
        assertEquals(ChallengeImage.HEIGHT, image.getHeight());
        assertFalse(challenge.toString().contains("=?"));
        String token = challenge.challengeId() + "." + issued.answer();
        assertDoesNotThrow(() -> verification.verify("emailCode", token));
        assertEquals(20019, code(() -> verification.verify("emailCode", token)));
    }

    @Test
    void missingMalformedWrongOrUnknownAnswersAreRejectedAndConsumeTheChallenge() {
        var verification = new ArithmeticVerification(store, true, Duration.ofMinutes(2));
        assertEquals(20019, code(() -> verification.verify("emailCode", null)));
        assertEquals(20019, code(() -> verification.verify("emailCode", "not-a-token")));
        assertEquals(20019, code(() -> verification.verify("emailCode", "AAAAAAAAAAAAAAAAAAAAAAAA.1")));
        var issued = verification.issue("emailCode");
        String id = issued.challenge().challengeId();
        assertEquals(20019, code(() -> verification.verify("emailCode", id + "." + (issued.answer() + 1))));
        assertEquals(
                20019,
                code(() -> verification.verify("emailCode", id + "." + issued.answer())),
                "a wrong attempt must consume the challenge");
    }

    @Test
    void questionsStayWithinTenAndNeverGoNegative() {
        var verification = new ArithmeticVerification(store, true, Duration.ofMinutes(2), new SecureRandom());
        for (int i = 0; i < 2000; i++) {
            var question = verification.question();
            var parts = question.text().replace("=?", "").split("[+-]");
            int left = Integer.parseInt(parts[0]);
            int right = Integer.parseInt(parts[1]);
            assertTrue(left <= 10 && right <= 10 && right > 0);
            assertEquals(question.text().contains("+") ? left + right : left - right, question.answer());
            assertTrue(question.answer() >= 0 && question.answer() <= 10);
        }
    }

    @Test
    void otherEntriesAndDisabledDeploymentsDoNotRequireAnAnswer() {
        var enabled = new ArithmeticVerification(store, true, Duration.ofMinutes(2));
        assertDoesNotThrow(() -> enabled.verify("login", null));
        assertDoesNotThrow(() -> enabled.verify("passwordReset", null));
        var disabled = new ArithmeticVerification(store, false, Duration.ofMinutes(2));
        assertFalse(disabled.enabled());
        assertDoesNotThrow(() -> disabled.verify("emailCode", null));
        assertThrows(IllegalArgumentException.class, () -> enabled.issue("login"));
    }
}
