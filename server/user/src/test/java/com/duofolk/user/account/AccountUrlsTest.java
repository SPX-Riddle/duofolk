package com.duofolk.user.account;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AccountUrlsTest {
    @Test
    void generatedLinksUseTheConfiguredPrefixExactlyOnce() {
        assertEquals(
                "https://example.org:8443/nested/chat", AccountUrls.base("https://example.org:8443/", "/nested/chat"));
        assertEquals(
                "https://example.org/nested/chat",
                AccountUrls.base("https://example.org/nested/chat/", "/nested/chat"));
        assertEquals("http://example.org", AccountUrls.base("http://example.org/", "/"));
        assertThrows(IllegalArgumentException.class, () -> AccountUrls.base("https://user:password@example.org", ""));
        assertThrows(IllegalArgumentException.class, () -> AccountUrls.base("https://example.org/?query=wrong", ""));
    }
}
