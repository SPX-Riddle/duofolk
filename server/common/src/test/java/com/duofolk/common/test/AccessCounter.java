package com.duofolk.common.test;

import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandStartedEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.containers.MySQLContainer;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Counts what an operation sends to its middleware, for the access budgets of the performance design (09 section 8).
 *
 * <p>MySQL: the server's global {@code Questions} counter, read on a connection of its own, so it includes what the
 * driver and the transaction manager send by themselves ({@code SET autocommit}, {@code COMMIT}, read-only checks).
 * Valkey: every command the given connection factory starts; a script counts once, a pipeline counts each of its
 * commands. HTTP: what the test's fakes of other services report through {@link #http()}.
 *
 * <p>The counts are global to the containers, so measure only while no background task runs against them.
 */
public final class AccessCounter implements AutoCloseable {
    private final AtomicLong valkey = new AtomicLong();
    private final AtomicLong http = new AtomicLong();
    private SingleConnectionDataSource status;
    private JdbcTemplate questions;

    /** What was counted, or the difference between two snapshots. */
    public record Counts(long mysql, long valkey, long http) {
        public Counts minus(Counts earlier) {
            return new Counts(mysql - earlier.mysql, valkey - earlier.valkey, http - earlier.http);
        }
    }

    /** An action that may throw, measured by {@link #during}. */
    @FunctionalInterface
    public interface Action {
        void run() throws Exception;
    }

    /** Counts the statements this MySQL server receives. */
    public AccessCounter count(MySQLContainer<?> mysql) {
        status = new SingleConnectionDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword(), true);
        questions = new JdbcTemplate(status);
        return this;
    }

    /** Counts the commands this connection factory starts from now on. */
    public AccessCounter count(TestRedis redis) {
        redis.factory().getRequiredNativeClient().addListener(new CommandListener() {
            @Override
            public void commandStarted(CommandStartedEvent event) {
                valkey.incrementAndGet();
            }
        });
        return this;
    }

    /** Records one call to another service; fakes of another service call this once per request. */
    public void http() {
        http.incrementAndGet();
    }

    /** Runs the action and returns what it sent. */
    public Counts during(Action action) throws Exception {
        var before = snapshot();
        action.run();
        var after = snapshot();
        // The status query of the second snapshot counts itself.
        var sent = after.minus(before);
        return new Counts(questions == null ? 0 : sent.mysql() - 1, sent.valkey(), sent.http());
    }

    private Counts snapshot() {
        long mysql = questions == null
                ? 0
                : questions.queryForObject("SHOW GLOBAL STATUS LIKE 'Questions'", (rs, i) -> rs.getLong(2));
        return new Counts(mysql, valkey.get(), http.get());
    }

    @Override
    public void close() {
        if (status != null) {
            status.destroy();
        }
    }
}
