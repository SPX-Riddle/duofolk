package com.duofolk.chat.delivery;

import com.duofolk.common.test.TestRedis;
import io.lettuce.core.event.command.CommandFailedEvent;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandStartedEvent;
import io.lettuce.core.event.command.CommandSucceededEvent;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Counts serial Valkey round trips: a command that starts while another is still waiting for its answer travels
 * with it, so only a command sent while none is outstanding begins a new round trip.
 */
final class TurnRounds implements CommandListener {
    private final AtomicInteger outstanding = new AtomicInteger();
    private final AtomicLong rounds = new AtomicLong();

    static TurnRounds on(TestRedis redis) {
        var listener = new TurnRounds();
        redis.factory().getRequiredNativeClient().addListener(listener);
        return listener;
    }

    long count() {
        return rounds.get();
    }

    @Override
    public void commandStarted(CommandStartedEvent event) {
        if (outstanding.getAndIncrement() == 0) {
            rounds.incrementAndGet();
        }
    }

    @Override
    public void commandSucceeded(CommandSucceededEvent event) {
        outstanding.decrementAndGet();
    }

    @Override
    public void commandFailed(CommandFailedEvent event) {
        outstanding.decrementAndGet();
    }
}
