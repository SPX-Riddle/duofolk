package com.duofolk.chat.connection;

import com.duofolk.chat.ChatProperties;
import com.duofolk.common.core.config.DeploymentProperties;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Objects;

@Configuration
@EnableConfigurationProperties(ChatProperties.class)
public class ChatConnectionConfiguration {
    @Bean(destroyMethod = "close")
    @DependsOnDatabaseInitialization
    WebSocketServer chatConnections(
            ChatProperties chat,
            DeploymentProperties deployment,
            StringRedisTemplate redis,
            LettuceConnectionFactory redisConnections,
            ConnectionEvents events,
            MeterRegistry metrics)
            throws InterruptedException {
        var server = new WebSocketServer(
                chat.wsPort(),
                Objects.toString(deployment.basePath(), ""),
                chat.maxConnections(),
                events,
                new RedisConnectionRoutes(redis, redisConnections),
                chat.maxPendingRequests());
        metrics.gauge("chat.connections.active", server, WebSocketServer::connectionCount);
        metrics.gauge("chat.connections.cleanup.pending", server, WebSocketServer::pendingCleanups);
        FunctionCounter.builder("chat.connections.cleanup.failures", server, WebSocketServer::cleanupFailures)
                .register(metrics);
        FunctionCounter.builder("chat.push.overload.dropped", server, WebSocketServer::droppedFrames)
                .register(metrics);
        return server;
    }

    /**
     * Closes the connections while Redis still answers, so their cleanup and the replica key's removal reach it. The
     * default phase stops before the Redis connection factory (phase 0); the destroy method alone runs after it.
     */
    @Bean
    SmartLifecycle chatConnectionsShutdown(WebSocketServer server) {
        return new SmartLifecycle() {
            private volatile boolean running;

            @Override
            public void start() {
                running = true;
            }

            @Override
            public void stop() {
                running = false;
                server.close();
            }

            @Override
            public boolean isRunning() {
                return running;
            }
        };
    }
}
