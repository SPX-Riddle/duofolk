package com.duofolk.common.test;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccessCounterIT {
    @Test
    void mysqlCountsEveryStatementTheServerReceived() throws Exception {
        DockerRequirement.check();
        try (var mysql = IntegrationContainers.mysql();
                var counter = new AccessCounter()) {
            mysql.start();
            var source =
                    new SingleConnectionDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword(), true);
            var jdbc = new JdbcTemplate(source);
            jdbc.execute("CREATE TABLE item (id BIGINT PRIMARY KEY, name VARCHAR(20) NOT NULL)");
            var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
            counter.count(mysql);

            long before = sessionQuestions(jdbc);
            var counted = counter.during(() -> {
                jdbc.update("INSERT INTO item (id, name) VALUES (?, ?)", 1, "a");
                transactions.executeWithoutResult(status -> {
                    jdbc.queryForObject("SELECT name FROM item WHERE id = ?", String.class, 1);
                    jdbc.update("UPDATE item SET name = ? WHERE id = ?", "b", 1);
                });
            });
            // The second status query counts itself.
            long received = sessionQuestions(jdbc) - before - 1;

            // The insert, then SET autocommit=0, the select, the update, COMMIT and SET autocommit=1.
            assertEquals(6, counted.mysql());
            assertEquals(received, counted.mysql());
            source.destroy();
        }
    }

    @Test
    void aScriptIsOneCommandAndAPipelineCountsEachCommand() throws Exception {
        DockerRequirement.check();
        try (var valkey = IntegrationContainers.valkey();
                var counter = new AccessCounter()) {
            valkey.start();
            try (var redis = TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379))) {
                counter.count(redis);
                var template = redis.template();
                var script = new DefaultRedisScript<>(
                        "redis.call('SET', KEYS[1], 'a'); return redis.call('INCR', KEYS[2])", Long.class);
                template.execute(script, List.of("{x}:a", "{x}:b"));
                var scripted = counter.during(() -> template.execute(script, List.of("{x}:a", "{x}:b")));
                var pipelined = counter.during(() -> template.executePipelined(new SessionCallback<Object>() {
                    @Override
                    @SuppressWarnings("unchecked")
                    public Object execute(RedisOperations operations) {
                        var values = ((RedisOperations<String, String>) operations).opsForValue();
                        values.set("p:1", "1");
                        values.set("p:2", "2");
                        values.get("p:1");
                        return null;
                    }
                }));

                assertEquals(1, scripted.valkey());
                assertEquals(3, pipelined.valkey());
                assertTrue(scripted.mysql() == 0 && scripted.http() == 0);
            }
        }
    }

    private static long sessionQuestions(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SHOW SESSION STATUS LIKE 'Questions'", (rs, i) -> rs.getLong(2));
    }
}
