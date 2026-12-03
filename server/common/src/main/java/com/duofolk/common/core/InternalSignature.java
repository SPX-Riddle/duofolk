package com.duofolk.common.core;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

public final class InternalSignature {
    private InternalSignature() {}

    public static String sign(String caller, long expiresAtEpochSeconds, String secret) {
        return hmac(payload(caller, expiresAtEpochSeconds), secret);
    }

    public static boolean verify(
            String caller,
            long expiresAtEpochSeconds,
            String signature,
            String currentSecret,
            String previousSecret,
            Clock clock) {
        if (expiresAtEpochSeconds < Instant.now(clock).minusSeconds(30).getEpochSecond()) {
            return false;
        }
        String payload = payload(caller, expiresAtEpochSeconds);
        return constantTime(signature, hmac(payload, currentSecret))
                || (previousSecret != null && constantTime(signature, hmac(payload, previousSecret)));
    }

    private static String payload(String caller, long expiresAt) {
        return caller + "." + expiresAt;
    }

    private static String hmac(String payload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    private static boolean constantTime(String a, String b) {
        return a != null
                && MessageDigest.isEqual(a.getBytes(StandardCharsets.US_ASCII), b.getBytes(StandardCharsets.US_ASCII));
    }
}
