package com.duofolk.common.test;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class IsolatedApplicationTest {
    @Configuration(proxyBeanMethods = false)
    static class Empty {}

    @Test
    void environmentVariablesOfTheShellNeverReachTheService() {
        assertNotNull(System.getenv("PATH"));
        try (var context = IsolatedApplication.run(
                new Class<?>[] {Empty.class},
                "--spring.main.web-application-type=none",
                "--REDIS_URL=redis://x:6379")) {
            var environment = context.getEnvironment();
            assertNull(environment.getProperty("PATH"));
            assertEquals("127.0.0.1:1", environment.getProperty("ROCKETMQ_ENDPOINTS"));
            assertEquals("redis://x:6379", environment.getProperty("REDIS_URL"));
            assertArrayEquals(new String[] {"dev"}, environment.getActiveProfiles());
        }
    }
}
