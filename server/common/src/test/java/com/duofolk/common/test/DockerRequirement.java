package com.duofolk.common.test;

import org.junit.jupiter.api.Assumptions;
import org.testcontainers.DockerClientFactory;

public final class DockerRequirement {
    private DockerRequirement() {}

    public static void check() {
        boolean available = DockerClientFactory.instance().isDockerAvailable();
        if (!available && System.getenv("CI") != null) {
            throw new IllegalStateException("Docker is required for integration tests in CI");
        }
        Assumptions.assumeTrue(available, "Docker unavailable: integration tests were NOT executed");
    }
}
