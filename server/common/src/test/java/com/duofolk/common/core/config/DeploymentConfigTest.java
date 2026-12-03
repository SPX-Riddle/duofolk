package com.duofolk.common.core.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DeploymentConfigTest {
    @Test
    void keepsTheConfiguredDisplayZone() {
        var c = new DeploymentConfig("test-secret-012345678901234567890123", "UTC", 16000, 20 * 1024 * 1024, 30);
        assertEquals("UTC", c.displayTimeZone());
    }

    @Test
    void requiresTheDisplayZoneFromConfiguration() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new DeploymentConfig("test-secret-012345678901234567890123", null, 1, 1, 30));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DeploymentConfig("test-secret-012345678901234567890123", " ", 1, 1, 30));
    }

    @Test
    void rejectsMissingSecretBadZoneAndOutOfRangeValues() {
        assertThrows(IllegalArgumentException.class, () -> new DeploymentConfig("", "UTC", 1, 1, 30));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DeploymentConfig("test-secret-012345678901234567890123", "Not/AZone", 1, 1, 30));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DeploymentConfig("test-secret-012345678901234567890123", "UTC", 16001, 1, 30));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DeploymentConfig("test-secret-012345678901234567890123", "UTC", 1, 1, 9));
    }
}
