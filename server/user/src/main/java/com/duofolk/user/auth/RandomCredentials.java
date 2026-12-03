package com.duofolk.user.auth;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

public final class RandomCredentials {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] ALPHABET =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();

    private RandomCredentials() {}

    public static String create(String prefix) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        var value = new BigInteger(1, bytes);
        char[] encoded = new char[43];
        for (int i = encoded.length - 1; i >= 0; i--) {
            var division = value.divideAndRemainder(BigInteger.valueOf(62));
            encoded[i] = ALPHABET[division[1].intValue()];
            value = division[0];
        }
        return prefix + new String(encoded);
    }

    public static String digest(String value) {
        return HexFormat.of().formatHex(sha256(value));
    }

    public static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
