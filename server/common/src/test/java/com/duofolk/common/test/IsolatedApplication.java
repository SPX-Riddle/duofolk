package com.duofolk.common.test;

import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Starts a service with the {@code dev} profile for an integration test, configured only by the given arguments.
 *
 * <p>The dev profile reads middleware addresses from environment variables. A shell that has an instance's
 * {@code .env} exported would otherwise point the test at that instance, and the instance would act on the test's
 * events. So environment variables never reach the service, and every address the test does not pass points at a
 * closed local port.
 */
public final class IsolatedApplication {
    private static final String CLOSED = "127.0.0.1:1";
    private static final Map<String, String> UNREACHABLE = Map.of(
            "MYSQL_HOST", "127.0.0.1",
            "MYSQL_PORT", "1",
            "REDIS_URL", "redis://" + CLOSED,
            "ROCKETMQ_ENDPOINTS", CLOSED,
            "ES_URL", "http://" + CLOSED,
            "S3_ENDPOINT", "http://" + CLOSED,
            "USER_SERVICE_URL", "http://" + CLOSED,
            "CHAT_SERVICE_URL", "http://" + CLOSED,
            "ADMIN_SERVICE_URL", "http://" + CLOSED);

    private IsolatedApplication() {}

    public static ConfigurableApplicationContext run(Class<?>[] sources, String... args) {
        var application = new SpringApplication(sources);
        application.setEnvironment(new StandardEnvironment() {
            @Override
            protected void customizePropertySources(MutablePropertySources propertySources) {
                super.customizePropertySources(propertySources);
                propertySources.remove(SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
            }
        });
        return application.run(arguments(args));
    }

    /** Repeating an option would make Spring join the values, so the given arguments replace the defaults. */
    static String[] arguments(String... args) {
        var options = new LinkedHashMap<String, String>();
        options.put("spring.profiles.active", "dev");
        options.putAll(UNREACHABLE);
        List<String> others = new ArrayList<>();
        for (String arg : args) {
            int equals = arg.indexOf('=');
            if (arg.startsWith("--") && equals > 2) {
                options.put(arg.substring(2, equals), arg.substring(equals + 1));
            } else {
                others.add(arg);
            }
        }
        List<String> result = new ArrayList<>();
        options.forEach((name, value) -> result.add("--" + name + "=" + value));
        result.addAll(others);
        return result.toArray(String[]::new);
    }
}
