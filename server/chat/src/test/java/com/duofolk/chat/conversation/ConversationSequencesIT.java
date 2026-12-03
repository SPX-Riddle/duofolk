package com.duofolk.chat.conversation;

import com.duofolk.chat.conversation.mapper.ConversationSequenceMapper;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Conversation sequence numbers from Valkey (09 section 6.2, 6.3) and what taking them costs. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConversationSequencesIT {
    static final Duration EXPIRY = Duration.ofHours(3);

    MySQLContainer<?> mysql;
    GenericContainer<?> valkey;
    HikariDataSource source;
    JdbcTemplate jdbc;
    TestRedis connection;
    StringRedisTemplate redis;
    AccessCounter counter;
    ConversationSequenceMapper mapper;
    ValkeyConversationSequences sequences;
    /** Round trips to Valkey: RedisCalls sends each batch in one callback on the shared connection. */
    final AtomicInteger roundTrips = new AtomicInteger();

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql()
                // As application.yml: a send and a delivery send several statements at once.
                .withUrlParam("allowMultiQueries", "true")
                .withDatabaseName("chat_sequences")
                .withUrlParam("connectionTimeZone", "UTC")
                .withUrlParam("forceConnectionTimeZoneToSession", "true")
                .withUrlParam("useLocalSessionState", "true");
        mysql.start();
        valkey = IntegrationContainers.valkey();
        valkey.start();
        connection = connect(valkey);
        redis = connection.template();
        source = new HikariDataSource();
        source.setJdbcUrl(mysql.getJdbcUrl());
        source.setUsername(mysql.getUsername());
        source.setPassword(mysql.getPassword());
        source.setMaximumPoolSize(8);
        jdbc = new JdbcTemplate(source);
        TestSchema.apply(source, "chat");
        mapper = TestMybatis.template(source, "classpath*:mapper/conversation/ConversationSequenceMapper.xml")
                .getMapper(ConversationSequenceMapper.class);
        var counted = new StringRedisTemplate(connection.factory()) {
            @Override
            public <T> T execute(RedisCallback<T> action) {
                roundTrips.incrementAndGet();
                return super.execute(action);
            }
        };
        sequences = new ValkeyConversationSequences(counted, mapper, EXPIRY);
        counter = new AccessCounter().count(mysql).count(connection);
    }

    @AfterAll
    void stop() {
        if (counter != null) {
            counter.close();
        }
        if (connection != null) {
            connection.close();
        }
        if (source != null) {
            source.close();
        }
        if (valkey != null) {
            valkey.stop();
        }
        if (mysql != null) {
            mysql.stop();
        }
    }

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE TABLE message");
        jdbc.execute("TRUNCATE TABLE conversation");
        redis.execute((RedisCallback<Object>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
    }

    /**
     * The tests' in-memory counters: never below what the database used, even for rows written by other means, and
     * {@code clear()} loses the counters, so a number handed out but not stored comes again.
     */
    @Test
    void theInMemoryCountersStayAboveTheDatabaseAndLoseUnstoredNumbersOnClear() {
        var memory = new MemorySequences(mapper);
        conversation(21, 0);
        messages(21, 3);
        assertEquals(4, memory.next(21));
        // A row written without the counter, such as a creation numbering its first messages itself.
        for (long seq = 4; seq <= 6; seq++) {
            jdbc.update(
                    "INSERT INTO message(conversation_id, id, seq, kind, mentions, sent_at)"
                            + " VALUES (21, ?, ?, 'user', JSON_ARRAY(), UTC_TIMESTAMP(3))",
                    21000 + seq,
                    seq);
        }
        assertEquals(7, memory.next(21));
        assertEquals(8, memory.reserveEach(Map.of(21L, 2)).get(21L));
        memory.clear();
        // 7 to 9 were handed out but not stored; a counter that lost them hands them out again.
        assertEquals(7, memory.next(21));
    }

    static TestRedis connect(GenericContainer<?> container) {
        return TestRedis.connect("redis://" + container.getHost() + ":" + container.getMappedPort(6379));
    }

    void conversation(long id, long lastSeq) {
        jdbc.update(
                "INSERT INTO conversation(id, kind, last_seq, created_at, updated_at)"
                        + " VALUES (?, 'group', ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))",
                id,
                lastSeq);
    }

    void messages(long conversation, long upTo) {
        for (long seq = 1; seq <= upTo; seq++) {
            jdbc.update(
                    "INSERT INTO message(conversation_id, id, seq, kind, mentions, sent_at)"
                            + " VALUES (?, ?, ?, 'user', JSON_ARRAY(), UTC_TIMESTAMP(3))",
                    conversation,
                    conversation * 1000 + seq,
                    seq);
        }
    }

    long counterValue(long conversation) {
        return Long.parseLong(redis.opsForValue().get(ValkeyConversationSequences.key(conversation)));
    }

    /** What one call sent: statements, Valkey commands and Valkey round trips. */
    record Cost(long mysql, long valkeyCommands, int valkeyRoundTrips) {}

    Cost cost(String operation, AccessCounter.Action action) throws Exception {
        int before = roundTrips.get();
        var counts = counter.during(action);
        var cost = new Cost(counts.mysql(), counts.valkey(), roundTrips.get() - before);
        System.out.printf(
                "ACCESS %s mysql=%d valkeyCommands=%d valkeyRoundTrips=%d http=%d%n",
                operation, cost.mysql(), cost.valkeyCommands(), cost.valkeyRoundTrips(), counts.http());
        assertEquals(0, counts.http());
        return cost;
    }

    @Test
    void aHitIsOneValkeyCallAndAMissAddsOneStatement() throws Exception {
        conversation(1, 37);
        messages(1, 37);
        long[] taken = new long[4];
        var missNext = cost("next miss", () -> taken[0] = sequences.next(1));
        var hitNext = cost("next hit", () -> taken[1] = sequences.next(1));
        var hitReserveOne = cost("reserve(1) hit", () -> taken[2] = sequences.reserve(1, 1));
        var hitReserveTen = cost("reserve(10) hit", () -> taken[3] = sequences.reserve(1, 10));
        assertEquals(List.of(38L, 39L, 40L, 41L), List.of(taken[0], taken[1], taken[2], taken[3]));
        assertEquals(50, counterValue(1));
        assertEquals(new Cost(1, 2, 2), missNext);
        assertEquals(new Cost(0, 1, 1), hitNext);
        assertEquals(hitNext, hitReserveOne);
        assertEquals(hitNext, hitReserveTen);

        conversation(2, 0);
        conversation(3, 0);
        var missReserveOne = cost("reserve(1) miss", () -> assertEquals(1, sequences.reserve(2, 1)));
        var missReserveTen = cost("reserve(10) miss", () -> assertEquals(1, sequences.reserve(3, 10)));
        assertEquals(missNext, missReserveOne);
        assertEquals(missNext, missReserveTen);
        assertEquals(10, counterValue(3));
        assertEquals(11, sequences.next(3));
    }

    @Test
    void reserveEachCostsTheSameRoundTripsForOneAndAHundredConversations() throws Exception {
        for (int size : new int[] {1, 100}) {
            long base = size * 1000L;
            var counts = new LinkedHashMap<Long, Integer>();
            for (int i = 0; i < size; i++) {
                long id = base + i;
                conversation(id, 0);
                // Every third conversation has messages, so its range starts above them.
                if (i % 3 == 0) {
                    messages(id, 4);
                }
                counts.put(id, i % 4 + 1);
            }
            var taken = new ArrayList<Map<Long, Long>>();
            var missing = cost("reserveEach miss " + size, () -> taken.add(sequences.reserveEach(counts)));
            var hit = cost("reserveEach hit " + size, () -> taken.add(sequences.reserveEach(counts)));
            assertEquals(new Cost(1, 2L * size, 2), missing);
            assertEquals(new Cost(0, size, 1), hit);
            for (var entry : counts.entrySet()) {
                long id = entry.getKey();
                int count = entry.getValue();
                long start = (id - base) % 3 == 0 ? 5 : 1;
                assertEquals(start, taken.get(0).get(id));
                assertEquals(start + count, taken.get(1).get(id));
                assertEquals(start + 2L * count - 1, counterValue(id));
            }

            // Some counters exist and some do not: still one statement, for the missing ones only.
            var mixed = new LinkedHashMap<Long, Integer>();
            mixed.put(base, 2);
            mixed.put(base + 500, 3);
            var partly = cost("reserveEach mixed " + size, () -> taken.add(sequences.reserveEach(mixed)));
            assertEquals(new Cost(1, 3, 2), partly);
            assertEquals(5 + 2L * counts.get(base), taken.get(2).get(base));
            assertEquals(1, taken.get(2).get(base + 500));
        }
        assertEquals(Map.of(), sequences.reserveEach(Map.of()));
        assertThrows(IllegalArgumentException.class, () -> sequences.reserveEach(Map.of(1L, 0)));
    }

    @Test
    void aMissingCounterStartsAboveTheStoredMessages() {
        conversation(7, 37);
        messages(7, 37);
        assertEquals(38, sequences.next(7));
        // A conversation row that is not written yet, or lags behind its messages.
        messages(8, 5);
        assertEquals(6, sequences.next(8));
        assertEquals(1, sequences.next(9));
    }

    @Test
    void aMissingCounterStartsAboveMessagesThatRetentionDeleted() {
        // Retention deleted every message and left last_seq, with expired_before_seq at last_seq + 1.
        conversation(7, 40);
        jdbc.update("UPDATE conversation SET expired_before_seq = 41 WHERE id = 7");
        assertEquals(41, sequences.next(7));
        conversation(8, 40);
        messages(8, 12);
        assertEquals(41, sequences.reserve(8, 3));
    }

    @Test
    void recoverRaisesACounterThatLostWrites() throws Exception {
        conversation(4, 37);
        messages(4, 37);
        assertEquals(38, sequences.next(4));
        // Valkey lost the writes since a snapshot: the counter went back below the stored messages.
        redis.opsForValue().set(ValkeyConversationSequences.key(4), "5");
        var recovered = cost("recover", () -> sequences.recover(4));
        assertEquals(new Cost(1, 1, 1), recovered);
        assertTrue(sequences.next(4) > 37);
        // A counter already above the stored messages is left as it is.
        long before = counterValue(4);
        sequences.recover(4);
        assertEquals(before + 1, sequences.next(4));
        // A counter that Valkey lost entirely.
        redis.delete(ValkeyConversationSequences.key(4));
        sequences.recover(4);
        assertEquals(38, sequences.next(4));
    }

    @Test
    void everyTakeSetsTheConfiguredExpiry() {
        conversation(5, 0);
        String key = ValkeyConversationSequences.key(5);
        sequences.next(5);
        assertExpiry(key);
        redis.expire(key, Duration.ofSeconds(100));
        sequences.reserve(5, 4);
        assertExpiry(key);
        redis.expire(key, Duration.ofSeconds(100));
        sequences.recover(5);
        assertExpiry(key);
    }

    void assertExpiry(String key) {
        long seconds = redis.getExpire(key);
        assertTrue(seconds > EXPIRY.toSeconds() - 5 && seconds <= EXPIRY.toSeconds(), "TTL " + seconds);
    }

    @Test
    void concurrentTakersNeverShareANumber() throws Exception {
        // The counter is missing, so the first takers race through the initialization as well.
        conversation(6, 37);
        messages(6, 37);
        var numbers = ConcurrentHashMap.<Long>newKeySet();
        var ranges = new ArrayList<long[]>();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(20)) {
            var takers = new ArrayList<Future<?>>();
            for (int t = 0; t < 20; t++) {
                takers.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 50; i++) {
                        assertTrue(numbers.add(sequences.next(6)));
                    }
                    return null;
                }));
            }
            for (int t = 0; t < 20; t++) {
                int count = t % 5 + 1;
                takers.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 10; i++) {
                        long first = sequences.reserve(6, count);
                        synchronized (ranges) {
                            ranges.add(new long[] {first, first + count - 1});
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var taker : takers) {
                taker.get();
            }
        }
        assertEquals(1000, numbers.size());
        Set<Long> all = new HashSet<>(numbers);
        long reserved = 0;
        for (var range : ranges) {
            for (long n = range[0]; n <= range[1]; n++) {
                assertTrue(all.add(n), "Number " + n + " was taken twice");
                reserved++;
            }
        }
        assertEquals(10 * 4 * (1 + 2 + 3 + 4 + 5), reserved);
        // Every number above the stored messages, without a gap since nothing failed.
        assertEquals(38, all.stream().mapToLong(Long::longValue).min().orElseThrow());
        assertEquals(
                37 + all.size(), all.stream().mapToLong(Long::longValue).max().orElseThrow());
    }

    @Test
    void aPausedValkeyIsARetryableFailure() {
        conversation(9, 0);
        try (var paused = IntegrationContainers.valkey()) {
            paused.start();
            try (var own = connect(paused)) {
                var onPaused = new ValkeyConversationSequences(own.template(), mapper, EXPIRY);
                assertEquals(1, onPaused.next(9));
                var docker = paused.getDockerClient();
                docker.pauseContainerCmd(paused.getContainerId()).exec();
                try {
                    var failure = assertThrows(DataAccessException.class, () -> onPaused.next(9));
                    // What CommonExceptionHandler and WebSocketPeer.classify answer as UNAVAILABLE.
                    assertTrue(
                            failure instanceof TransientDataAccessException
                                    || failure instanceof DataAccessResourceFailureException,
                            failure.toString());
                } finally {
                    docker.unpauseContainerCmd(paused.getContainerId()).exec();
                }
                assertInstanceOf(Long.class, onPaused.next(9));
            }
        }
    }
}
