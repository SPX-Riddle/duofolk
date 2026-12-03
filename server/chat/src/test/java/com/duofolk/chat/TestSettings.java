package com.duofolk.chat;

import com.duofolk.common.core.config.DeploymentConfig;

/** The application.yml defaults, for tests that build chat components without Spring. */
public final class TestSettings {
    private TestSettings() {}

    public static ChatProperties chat() {
        return chat("0.0.0");
    }

    public static ChatProperties chat(String connectorMinVersion) {
        return new ChatProperties(
                "127.0.0.1",
                8090,
                30_000,
                30,
                75,
                600,
                600,
                connectorMinVersion,
                "0.0.0",
                128,
                "duofolk-message-v1-",
                120,
                86_400,
                500,
                1,
                30,
                new ChatProperties.Attachment(30, 7, 24, 3600));
    }

    public static DeploymentConfig deployment() {
        return new DeploymentConfig("test-internal-secret-0123456789012345", "Asia/Shanghai", 16_000, 20_971_520, 30);
    }
}
