package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.search.MessageSearch;
import com.duofolk.chat.search.MessageSearchIndex;
import com.duofolk.common.test.AccessCounter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The search synchronization that runs every second (09 section 5.7): the months with messages are read from the
 * database again only in a new month, while rebuilding, or when a message of a month the list lacks is indexed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SearchMonthsAccessIT {
    ReadFixture fixture;

    /** Indices in memory, so the synchronization needs no Elasticsearch. */
    static final class Indices extends MessageSearchIndex {
        final Set<String> created = ConcurrentHashMap.newKeySet();
        final Set<Long> written = ConcurrentHashMap.newKeySet();

        Indices() {
            super(null, "it-message-");
        }

        @Override
        public Map<String, State> states(List<String> names) {
            var result = new java.util.LinkedHashMap<String, State>();
            names.forEach(name -> result.put(
                    name, created.contains(name) ? new State(true, Watermark.EMPTY) : new State(false, null)));
            return result;
        }

        @Override
        public boolean exists(String name) {
            return created.contains(name);
        }

        @Override
        public boolean ensure(String name) {
            return created.add(name);
        }

        @Override
        public void advance(Collection<String> indices, Watermark mark) {}

        @Override
        public List<Document> writeAll(List<Document> documents) {
            documents.forEach(document -> written.add(document.messageId()));
            return List.of();
        }

        @Override
        public Set<String> indices() {
            return Set.copyOf(created);
        }
    }

    @BeforeAll
    void start() {
        fixture = new ReadFixture();
        fixture.reset();
    }

    @AfterAll
    void stop() {
        if (fixture != null) {
            fixture.close();
        }
    }

    /** The message mapper, counting the scans for the months with messages. */
    MessageMapper counting(AtomicInteger scans) {
        var real = fixture.mappers.messages;
        return (MessageMapper) Proxy.newProxyInstance(
                MessageMapper.class.getClassLoader(), new Class<?>[] {MessageMapper.class}, (proxy, method, args) -> {
                    if (method.getName().equals("listRetainedMonths")) {
                        scans.incrementAndGet();
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }

    @Test
    void anIdleRunDoesNotReadTheMonthsAgainAndANewMonthStillGetsItsIndex() throws Exception {
        fixture.reset();
        var indices = new Indices();
        var scans = new AtomicInteger();
        var m = fixture.mappers;
        var search = new MessageSearch(
                fixture.db,
                indices,
                fixture.queries,
                fixture.accounts,
                m.indexTasks,
                m.searchRebuilds,
                counting(scans),
                m.searchSync);
        search.synchronize();
        assertTrue(indices.created.isEmpty(), "no month has messages yet");

        // The first message of a month the list lacks: its index is created and the message written.
        long c = fixture.group("months");
        long message = fixture.send(c, FIRST, "the first of the month");
        search.synchronize();
        assertEquals(Set.of(indices.index(Instant.now())), indices.created);
        assertTrue(indices.written.contains(message));

        search.synchronize();
        int before = scans.get();
        var idle = fixture.counter.during(search::synchronize);
        fixture.report("idle search synchronization", 1, idle);
        var again = fixture.counter.during(search::synchronize);
        fixture.report("month scans in 2 idle runs", 2, new AccessCounter.Counts(scans.get() - before, 0, 0));
        assertEquals(idle, again);
        assertEquals(before, scans.get(), "an idle run in the same month does not scan the months");
        assertEquals(
                0,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message_index_task WHERE state <> 'completed'", Integer.class));
    }

    /** A run that indexes {@code count} new messages, each with an attachment, after a run that made the index. */
    AccessCounter.Counts indexing(int count) throws Exception {
        fixture.reset();
        var indices = new Indices();
        var m = fixture.mappers;
        var search = new MessageSearch(
                fixture.db,
                indices,
                fixture.queries,
                fixture.accounts,
                m.indexTasks,
                m.searchRebuilds,
                m.messages,
                m.searchSync);
        long c = fixture.group("indexing");
        search.synchronize();
        var sent = new java.util.ArrayList<Long>();
        for (int i = 0; i < count; i++) {
            long message = fixture.send(c, FIRST, "message " + i);
            fixture.attachment(c, message, Instant.now().plusSeconds(86400));
            sent.add(message);
        }
        var counts = fixture.counter.during(search::synchronize);
        fixture.report("search synchronization indexing messages", count, counts);
        assertTrue(indices.written.containsAll(sent));
        assertEquals(
                0,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message_index_task WHERE state <> 'completed'", Integer.class));
        return counts;
    }

    @Test
    void indexingOneOrTwentyMessagesSendsTheSameStatements() throws Exception {
        assertEquals(indexing(1), indexing(20));
    }
}
