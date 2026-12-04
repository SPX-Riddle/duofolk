package com.duofolk.common.test;

import io.lettuce.core.LettuceFutures;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import io.lettuce.core.event.command.CommandStartedEvent;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandType;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedisRoundsTest {
    /** Replies can arrive during dispatch, or remain pending until the test completes them. */
    static final class Driver {
        final RedisRounds rounds = new RedisRounds();
        final List<AsyncCommand<Object, Object, Object>> replies = new ArrayList<>();
        final RedisClusterAsyncCommands<byte[], byte[]> commands;
        final boolean immediate;

        @SuppressWarnings("unchecked")
        Driver(boolean immediate) {
            this.immediate = immediate;
            var nativeCommands = Proxy.newProxyInstance(
                    RedisClusterAsyncCommands.class.getClassLoader(),
                    new Class<?>[] {RedisClusterAsyncCommands.class},
                    (proxy, method, args) -> send());
            commands = (RedisClusterAsyncCommands<byte[], byte[]>) rounds.commands(nativeCommands);
        }

        AsyncCommand<Object, Object, Object> send() {
            var reply = new AsyncCommand<>(new Command<Object, Object, Object>(CommandType.GET, null));
            replies.add(reply);
            rounds.commandStarted(new CommandStartedEvent(reply, System.nanoTime()));
            if (immediate) {
                reply.complete(new byte[] {2});
            }
            return reply;
        }

        RedisFuture<byte[]> read() {
            return commands.get(new byte[] {1});
        }
    }

    @Test
    void completedRepliesDoNotSplitCommandsSentWithoutWaiting() throws Exception {
        var driver = new Driver(true);
        var first = driver.read();
        var second = driver.read();
        assertEquals(1, driver.rounds.count());
        assertTrue(LettuceFutures.awaitAll(1, TimeUnit.SECONDS, first, second));
        first.get();
        second.get();
        driver.read().get();
        assertEquals(2, driver.rounds.count());
    }

    @Test
    void pendingRepliesAreCountedTheSameAsImmediateReplies() throws Exception {
        var driver = new Driver(false);
        var first = driver.read();
        var second = driver.read();
        assertEquals(1, driver.rounds.count());
        driver.replies.forEach(reply -> reply.complete(new byte[] {2}));
        assertTrue(LettuceFutures.awaitAll(1, TimeUnit.SECONDS, first, second));
        first.get();
        second.get();
        driver.read();
        assertEquals(2, driver.rounds.count());
    }

    @Test
    void serialWaitsRemainSeparateEvenWithoutCompletionListenerCallbacks() throws Exception {
        var driver = new Driver(true);
        driver.read().get();
        driver.read().get();
        driver.read().get();
        assertEquals(3, driver.rounds.count());
    }

    @Test
    void retrievingACompletableFutureDoesNotWaitButJoiningItDoes() {
        var driver = new Driver(true);
        var first = driver.read().toCompletableFuture();
        var second = driver.read();
        assertEquals(1, driver.rounds.count());
        first.join();
        second.toCompletableFuture().join();
        driver.read();
        assertEquals(2, driver.rounds.count());
    }

    @Test
    void observingAnOldReplyCannotEndANewerRound() throws Exception {
        var driver = new Driver(true);
        var first = driver.read();
        first.get();
        driver.read();
        first.get();
        driver.read();
        assertEquals(2, driver.rounds.count());
    }

    @Test
    void aSynchronousCommandSharesPendingDispatchesAndEndsTheirRound() throws Exception {
        var driver = new Driver(true);
        var pending = driver.read();
        driver.send();
        pending.get();
        assertEquals(1, driver.rounds.count());
        driver.send();
        driver.send();
        assertEquals(3, driver.rounds.count());
    }

    @Test
    void aFailedWaitEndsItsRoundAndPreservesItsException() {
        var driver = new Driver(false);
        var pending = driver.read();
        var failure = new IllegalStateException("rejected");
        driver.replies.getFirst().completeExceptionally(failure);
        assertEquals(
                failure, assertThrows(ExecutionException.class, pending::get).getCause());
        driver.read();
        assertEquals(2, driver.rounds.count());
    }

    @Test
    void aTimedOutWaitEndsItsRound() throws Exception {
        var driver = new Driver(false);
        var pending = driver.read();
        assertFalse(pending.await(0, TimeUnit.NANOSECONDS));
        driver.read();
        assertEquals(2, driver.rounds.count());
    }
}
