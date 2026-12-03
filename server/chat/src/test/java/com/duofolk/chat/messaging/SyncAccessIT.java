package com.duofolk.chat.messaging;

import com.duofolk.common.core.protocol.ProtocolLimits;
import com.duofolk.common.test.AccessCounter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static com.duofolk.chat.messaging.ReadFixture.SECOND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What one page of {@code syncInbox} sends to MySQL, Valkey and the user service (09 section 8.2): the same for 20
 * and for 200 events of every kind, spread over many conversations, messages and turns.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SyncAccessIT {
    /** 09 section 8.2: a sync page of 200 events. */
    static final int SYNC_BUDGET = 15;

    ReadFixture fixture;
    long after;

    @BeforeAll
    void start() {
        fixture = new ReadFixture();
        fixture.reset();
        var conversations = new ArrayList<Long>();
        var messages = new ArrayList<long[]>();
        var turns = new ArrayList<long[]>();
        // The direct conversation first, so that both pages hold its summary and with it the peers' reads.
        long direct = fixture.direct();
        conversations.add(direct);
        messages.add(new long[] {direct, fixture.send(direct, SECOND, "hello")});
        for (int i = 0; i < 10; i++) {
            long group = fixture.group("sync " + i);
            conversations.add(group);
            for (int j = 0; j < 2; j++) {
                var unit = fixture.unit(group);
                for (long message : unit) {
                    messages.add(new long[] {group, message});
                }
                turns.add(new long[] {
                    group,
                    fixture.jdbc.queryForObject(
                            "SELECT turn_id FROM message WHERE conversation_id=? AND id=?",
                            Long.class,
                            group,
                            unit.get(2))
                });
            }
            // The newest message of each group is one the first person sees.
            messages.add(new long[] {group, fixture.send(group, SECOND, "the newest")});
        }
        after = fixture.inbox.current(FIRST.id());
        var events = new ArrayList<Inbox.Event>();
        for (int i = 0; i < 200; i++) {
            int round = i / 5;
            var stored = new LinkedHashMap<String, Object>();
            switch (i % 5) {
                case 0, 1 -> {
                    var message = messages.get((round * 2 + i % 5) % messages.size());
                    stored.put("kind", i % 5 == 0 ? "messageCreated" : "messageUpdated");
                    stored.put("conversationId", Long.toString(message[0]));
                    stored.put("messageId", Long.toString(message[1]));
                }
                case 2 -> {
                    stored.put("kind", "conversationUpdated");
                    stored.put("conversationId", Long.toString(conversations.get(round % conversations.size())));
                }
                case 3 -> {
                    var turn = turns.get(round % turns.size());
                    stored.put("kind", "turnUpdated");
                    stored.put("conversationId", Long.toString(turn[0]));
                    stored.put("turnId", Long.toString(turn[1]));
                }
                default -> {
                    stored.put("kind", "read");
                    stored.put("conversationId", Long.toString(conversations.get(round % conversations.size())));
                    stored.put("readSeq", "1");
                }
            }
            events.add(new Inbox.Event(FIRST.id(), stored, Map.of()));
        }
        fixture.inbox.append(events);
    }

    @AfterAll
    void stop() {
        if (fixture != null) {
            fixture.close();
        }
    }

    Map<String, Object> sync(int limit) {
        return fixture.notifications.sync(FIRST.id(), after, limit, ProtocolLimits.MAX_FRAME_BYTES / 2);
    }

    @Test
    void aPageCostsTheSameForTwentyAndTwoHundredEvents() throws Exception {
        int transactions = fixture.transactions.get();
        var twenty = fixture.counter.during(() -> sync(20));
        fixture.report("sync", 20, twenty);
        var page = fixture.counter.during(() -> sync(200));
        fixture.report("sync", 200, page);

        @SuppressWarnings("unchecked")
        var events = (List<Map<String, Object>>) sync(200).get("events");
        assertEquals(200, events.size(), "the whole page fits the frame");
        var filled = new HashSet<String>();
        for (var event : events) {
            for (String field : List.of("message", "conversation", "turn")) {
                if (event.get(field) != null) {
                    filled.add(event.get("kind") + ":" + field);
                }
            }
        }
        assertEquals(
                new HashSet<>(List.of(
                        "messageCreated:message",
                        "messageUpdated:message",
                        "conversationUpdated:conversation",
                        "turnUpdated:turn")),
                filled,
                "every kind of event carries what it refers to");
        assertFalse(
                events.stream()
                        .filter(e -> e.get("kind").toString().startsWith("message"))
                        .allMatch(e -> e.containsKey("message")),
                "messages the first person deleted are left out");
        assertEquals(transactions, fixture.transactions.get(), "sync opens no transaction");
        assertEquals(twenty, page, "the page does not grow with its events");
        assertTrue(total(page) <= SYNC_BUDGET, page.toString());
    }

    static long total(AccessCounter.Counts counts) {
        return counts.mysql() + counts.valkey() + counts.http();
    }
}
