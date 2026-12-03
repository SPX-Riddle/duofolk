package com.duofolk.user.auth;

import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.user.account.UserIdGenerator;
import com.duofolk.user.account.UserIdSequenceTransactions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Library objects of the authentication feature; its own classes are components. */
@Configuration
@EnableConfigurationProperties(AuthRateLimitProperties.class)
public class AuthConfiguration {
    /** Account data in Redis; a Redis failure is reported as authentication being unavailable. */
    @Bean
    ScriptedRedis accountRedis(StringRedisTemplate redis) {
        return new ScriptedRedis(redis, RedisSessionStore::unavailable);
    }

    /** Tests and deployments may supply another verification; the default is the arithmetic challenge. */
    @Bean
    @ConditionalOnMissingBean(HumanVerification.class)
    HumanVerification humanVerification(ArithmeticVerification challenges) {
        return (action, ip, token) -> challenges.verify(action, token);
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new PasswordWorkLimiter(new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2));
    }

    @Bean
    UserIdGenerator userIdGenerator(
            UserIdSequenceTransactions sequences, @Value("${duofolk.user-id-segment-size}") int segmentSize) {
        return UserIdGenerator.segmented(sequences, segmentSize);
    }
}
