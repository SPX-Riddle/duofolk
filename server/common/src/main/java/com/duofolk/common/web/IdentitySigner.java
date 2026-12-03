package com.duofolk.common.web;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

/** Signs the complete identity header; the header remains opaque to clients. */
public final class IdentitySigner {
    private IdentitySigner() {}

    public static String encode(CurrentIdentity identity) {
        String owner = identity.ownerId() == null ? "" : identity.ownerId();
        String raw = String.join(
                "|",
                identity.subjectId(),
                identity.subjectType().name(),
                owner,
                identity.credentialKind().name(),
                identity.credentialId() == null ? "" : identity.credentialId(),
                Long.toString(identity.expiresAt().getEpochSecond()),
                identity.sessionGeneration() == null ? "" : identity.sessionGeneration(),
                Long.toString(identity.statusVersion()));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static String sign(String identityHeader, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(mac.doFinal(identityHeader.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    public static CurrentIdentity verify(
            String identityHeader, String signature, String currentSecret, String previousSecret, Clock clock) {
        boolean valid = constantTime(signature, sign(identityHeader, currentSecret))
                || (previousSecret != null && constantTime(signature, sign(identityHeader, previousSecret)));
        if (!valid) {
            throw new SecurityException("invalid identity signature");
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(identityHeader), StandardCharsets.UTF_8);
            String[] p = raw.split("\\|", -1);
            // Older headers carry neither the session generation nor the authorization version.
            if (p.length != 6 && p.length != 8) {
                throw new IllegalArgumentException("invalid identity payload");
            }
            Instant expires = Instant.ofEpochSecond(Long.parseLong(p[5]));
            if (expires.isBefore(Instant.now(clock).minusSeconds(30))) {
                throw new SecurityException("expired identity signature");
            }
            return new CurrentIdentity(
                    p[0],
                    CurrentIdentity.SubjectType.valueOf(p[1]),
                    p[2].isEmpty() ? null : p[2],
                    CurrentIdentity.CredentialKind.valueOf(p[3]),
                    p[4].isEmpty() ? null : p[4],
                    expires,
                    p.length == 6 || p[6].isEmpty() ? null : p[6],
                    p.length == 6 ? 0 : Long.parseLong(p[7]));
        } catch (IllegalArgumentException e) {
            throw new SecurityException("invalid identity payload", e);
        }
    }

    private static boolean constantTime(String a, String b) {
        return a != null
                && MessageDigest.isEqual(a.getBytes(StandardCharsets.US_ASCII), b.getBytes(StandardCharsets.US_ASCII));
    }
}
