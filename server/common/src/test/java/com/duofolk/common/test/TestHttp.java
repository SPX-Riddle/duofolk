package com.duofolk.common.test;

import com.duofolk.common.web.InternalHttpProperties;

import java.time.Duration;

/** The application.yml internal HTTP timeouts, for tests that build clients without Spring. */
public final class TestHttp {
    public static final InternalHttpProperties TIMEOUTS =
            new InternalHttpProperties(Duration.ofSeconds(1), Duration.ofSeconds(3));

    private TestHttp() {}
}
