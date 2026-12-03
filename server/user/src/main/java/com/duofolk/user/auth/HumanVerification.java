package com.duofolk.user.auth;

/** Deployment integrations may replace the built-in arithmetic challenge bean; tokens must never be logged. */
@FunctionalInterface
public interface HumanVerification {
    void verify(String action, String clientIp, String token);
}
