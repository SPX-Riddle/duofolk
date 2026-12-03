package com.duofolk.common.redis;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Session credentials are stored in Redis only as their SHA-256 digest. */
public final class CredentialDigest {
    private CredentialDigest() {}

    public static String of(String credential) {
        if (credential == null || credential.isBlank()) {
            throw new IllegalArgumentException("Session credential is required");
        }
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256").digest(credential.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
