package com.duofolk.admin;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.redis.ScriptedRedis;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

@Configuration
public class AdminConfiguration {
    /** Administrator data in Redis; a Redis failure is reported as administrator authentication being unavailable. */
    @Bean
    ScriptedRedis adminRedis(StringRedisTemplate redis) {
        return new ScriptedRedis(redis, AdminErrors::unavailable);
    }

    @Bean
    PasswordEncoder adminPasswords() {
        var encoder = new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2);
        var permits = new Semaphore(4);
        return new PasswordEncoder() {
            private <T> T run(Supplier<T> action) {
                if (!permits.tryAcquire()) {
                    throw new ApiException(ErrorCode.UNAVAILABLE, "Password service is busy");
                }
                try {
                    return action.get();
                } finally {
                    permits.release();
                }
            }

            @Override
            public String encode(CharSequence raw) {
                return run(() -> encoder.encode(raw));
            }

            @Override
            public boolean matches(CharSequence raw, String encoded) {
                return run(() -> encoder.matches(raw, encoded));
            }
        };
    }

    @Bean
    ApplicationRunner initialAdministrator(
            AdminAccounts accounts,
            @Value("${duofolk.admin.initial-username}") String username,
            @Value("${duofolk.admin.initial-password}") String password) {
        return args -> accounts.initialize(username, password);
    }
}
