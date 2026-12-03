package com.duofolk.chat.conversation;

import com.duofolk.chat.conversation.mapper.ConversationSequenceMapper;
import com.duofolk.common.redis.RedisCalls;
import io.lettuce.core.LettuceFutures;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisException;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Keeps each conversation's highest assigned number in {@code chat:conv:{<id>}:seq} (09 section 6.2). A counter
 * that is missing, because the conversation was idle longer than its expiry or Valkey lost it, starts again above
 * the highest number the database has used (6.3). Each command touches one conversation's key only, so several
 * conversations are sent back to back on the shared connection, in any cluster slot.
 */
@Component
public class ValkeyConversationSequences implements ConversationSequences {
    /** What {@link #TAKE} answers for a missing counter; numbers start at 1. */
    private static final long MISSING = 0;
    /** How long a started number may take, as long as {@link RedisCalls} waits for a batch. */
    private static final long TIMEOUT_MILLIS = 2_000;

    private static final byte[] TAKE = RedisCalls.bytes("""
        if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
        local last = redis.call('INCRBY', KEYS[1], ARGV[1])
        redis.call('EXPIRE', KEYS[1], ARGV[2])
        return last
        """);
    /** Takes like {@link #TAKE} after raising the counter to at least ARGV[1]; a count of 0 only raises it. */
    private static final byte[] RAISE_AND_TAKE = RedisCalls.bytes("""
        if tonumber(redis.call('GET', KEYS[1]) or '0') < tonumber(ARGV[1]) then
          redis.call('SET', KEYS[1], ARGV[1])
        end
        local last = redis.call('INCRBY', KEYS[1], ARGV[2])
        redis.call('EXPIRE', KEYS[1], ARGV[3])
        return last
        """);

    private final StringRedisTemplate redis;
    private final ConversationSequenceMapper mapper;
    private final String expirySeconds;

    public ValkeyConversationSequences(
            StringRedisTemplate redis,
            ConversationSequenceMapper mapper,
            @Value("${duofolk.chat.sequence-expiry}") Duration expiry) {
        if (expiry.toSeconds() < 1) {
            throw new IllegalArgumentException("Invalid duofolk.chat.sequence-expiry");
        }
        this.redis = redis;
        this.mapper = mapper;
        this.expirySeconds = Long.toString(expiry.toSeconds());
    }

    public static String key(long conversationId) {
        return "chat:conv:{" + conversationId + "}:seq";
    }

    @Override
    public long next(long conversationId) {
        return reserve(conversationId, 1);
    }

    @Override
    public long reserve(long conversationId, int count) {
        return reserveEach(Map.of(conversationId, count)).get(conversationId);
    }

    @Override
    public LongSupplier start(long conversationId) {
        RedisFuture<Long> pending;
        try {
            pending = redis.execute((RedisCallback<RedisFuture<Long>>) connection -> {
                @SuppressWarnings("unchecked")
                var commands = (RedisClusterAsyncCommands<byte[], byte[]>) connection.getNativeConnection();
                return commands.eval(
                        TAKE,
                        ScriptOutputType.INTEGER,
                        new byte[][] {RedisCalls.bytes(key(conversationId))},
                        RedisCalls.bytes("1"),
                        RedisCalls.bytes(expirySeconds));
            });
        } catch (RedisException failure) {
            throw translated(failure);
        }
        return () -> {
            long last = await(pending);
            return last != MISSING
                    ? last
                    : initialize(List.of(conversationId), Map.of(conversationId, 1))
                            .getFirst();
        };
    }

    private static long await(RedisFuture<Long> pending) {
        try {
            if (!LettuceFutures.awaitAll(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS, pending)) {
                throw new QueryTimeoutException("Valkey did not answer the sequence script");
            }
            return pending.get();
        } catch (ExecutionException failure) {
            throw translated(failure.getCause() == null ? failure : failure.getCause());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RedisConnectionFailureException("Interrupted while taking a sequence", interrupted);
        } catch (RedisException failure) {
            throw translated(failure);
        }
    }

    @Override
    public Map<Long, Long> reserveEach(Map<Long, Integer> counts) {
        counts.values().forEach(count -> {
            if (count == null || count < 1) {
                throw new IllegalArgumentException("A reservation takes at least one number");
            }
        });
        var conversations = List.copyOf(counts.keySet());
        var last = new ArrayList<>(
                eval(TAKE, conversations, id -> List.of(counts.get(id).toString())));
        var missing = new ArrayList<Integer>();
        for (int i = 0; i < conversations.size(); i++) {
            if (last.get(i) == MISSING) {
                missing.add(i);
            }
        }
        if (!missing.isEmpty()) {
            var ids = missing.stream().map(conversations::get).toList();
            var raised = initialize(ids, counts);
            for (int i = 0; i < missing.size(); i++) {
                last.set(missing.get(i), raised.get(i));
            }
        }
        var first = new LinkedHashMap<Long, Long>();
        for (int i = 0; i < conversations.size(); i++) {
            long id = conversations.get(i);
            first.put(id, last.get(i) - counts.get(id) + 1);
        }
        return first;
    }

    /** Starts missing counters above what the database used and takes from them; the last number of each. */
    private List<Long> initialize(List<Long> conversations, Map<Long, Integer> counts) {
        var floors = highestUsed(conversations);
        return eval(
                RAISE_AND_TAKE,
                conversations,
                id -> List.of(floors.get(id), counts.get(id).toString()));
    }

    @Override
    public void recover(long conversationId) {
        var floors = highestUsed(List.of(conversationId));
        eval(RAISE_AND_TAKE, List.of(conversationId), id -> List.of(floors.get(id), "0"));
    }

    /** One statement for all the conversations; one without messages or a row has used nothing. */
    private Map<Long, String> highestUsed(List<Long> conversations) {
        var highest = new LinkedHashMap<Long, String>();
        conversations.forEach(id -> highest.put(id, "0"));
        mapper.highestUsed(conversations)
                .forEach(row -> highest.put(row.conversationId(), Long.toString(row.highest())));
        return highest;
    }

    /**
     * Runs the script once per conversation, all in one round trip. {@code arguments} gives a conversation's
     * arguments before the expiry, which every script takes last.
     */
    private List<Long> eval(byte[] script, List<Long> conversations, Function<Long, List<String>> arguments) {
        try {
            return RedisCalls.concurrently(redis, conversations, (commands, id) -> {
                        var args = new ArrayList<byte[]>();
                        arguments.apply(id).forEach(arg -> args.add(RedisCalls.bytes(arg)));
                        args.add(RedisCalls.bytes(expirySeconds));
                        return commands.eval(
                                script,
                                ScriptOutputType.INTEGER,
                                new byte[][] {RedisCalls.bytes(key(id))},
                                args.toArray(byte[][]::new));
                    })
                    .stream()
                    .map(Long.class::cast)
                    .toList();
        } catch (CompletionException failure) {
            throw translated(failure.getCause() == null ? failure : failure.getCause());
        } catch (RedisException failure) {
            throw translated(failure);
        }
    }

    /**
     * A Valkey that does not answer or rejects commands while disconnected becomes a resource failure, which HTTP
     * and WebSocket answer as the retryable {@code UNAVAILABLE}; an error the script itself raised would repeat.
     */
    private static DataAccessException translated(Throwable failure) {
        if (failure instanceof DataAccessException translated) {
            return translated;
        }
        if (failure instanceof RedisCommandExecutionException) {
            return new RedisSystemException("Valkey rejected the sequence script", failure);
        }
        return new RedisConnectionFailureException("Valkey cannot assign a conversation sequence", failure);
    }
}
