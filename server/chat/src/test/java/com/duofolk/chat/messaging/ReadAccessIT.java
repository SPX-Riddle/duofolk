package com.duofolk.chat.messaging;

import com.duofolk.chat.search.MessageSearchIndex;
import com.duofolk.common.search.SearchIndexes;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.IntegrationContainers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.List;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static com.duofolk.chat.messaging.ReadFixture.SECOND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the read paths of 09 section 8.2 send to MySQL, Valkey and the user service: a page costs the same however
 * many items it holds. Account reads are counted as HTTP calls of the current account port; they change with the
 * batch account interface of the user service.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ReadAccessIT {
    /** 09 section 8.2: reading 50 messages of history. */
    static final int HISTORY_BUDGET = 10;

    ReadFixture fixture;

    @BeforeAll
    void start() {
        fixture = new ReadFixture();
    }

    @AfterAll
    void stop() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @BeforeEach
    void reset() {
        fixture.reset();
    }

    AccessCounter.Counts history(long conversation) throws Exception {
        return fixture.counter.during(() -> fixture.queries.history(FIRST, conversation, null, null, null, 50));
    }

    int items(long conversation) {
        return ((List<?>) fixture.queries
                        .history(FIRST, conversation, null, null, null, 50)
                        .get("items"))
                .size();
    }

    static long total(AccessCounter.Counts counts) {
        return counts.mysql() + counts.valkey() + counts.http();
    }

    @Test
    void historyCostsTheSameForOneAndTwentyMessages() throws Exception {
        long c = fixture.group("plain");
        fixture.send(c, SECOND, "first");
        int transactions = fixture.mappers.transactionsBegun.get();
        var one = history(c);
        fixture.report("history", 1, one);
        for (int i = 1; i < 20; i++) {
            fixture.send(c, SECOND, "message " + i);
        }
        var twenty = history(c);
        fixture.report("history", 20, twenty);

        // The group's creation notice is the extra item.
        assertEquals(21, items(c));
        assertEquals(transactions, fixture.mappers.transactionsBegun.get(), "history opens no transaction");
        assertEquals(one, twenty, "the page does not grow with its messages");
        assertTrue(total(twenty) <= HISTORY_BUDGET, twenty.toString());
    }

    @Test
    void historyWithEveryRelationCostsTheSameForFiveAndFiftyMessages() throws Exception {
        long c = fixture.group("relations");
        fixture.unit(c);
        var few = history(c);
        fixture.report("history with every relation", items(c), few);
        for (int i = 0; i < 11; i++) {
            fixture.unit(c);
        }
        fixture.send(c, SECOND, "one more");
        var many = history(c);
        int shown = items(c);
        fixture.report("history with every relation", shown, many);

        // 50 rows: the creation notice, twelve units of four and one more; each unit's deleted message is not shown.
        assertEquals(1 + 12 * 3 + 1, shown);
        assertEquals(few, many, "the page does not grow with its messages");
        assertTrue(total(many) <= HISTORY_BUDGET, many.toString());
    }

    @Test
    void searchResultsAcrossConversationsCostTheSameForTwoAndTwentyHits() throws Exception {
        try (var elastic = IntegrationContainers.elasticsearch()) {
            var indexes = new SearchIndexes(elastic.client());
            var index = new MessageSearchIndex(indexes, elastic.prefix() + "message-");
            var search = fixture.mappers.search(fixture.db, index, fixture.queries, fixture.accounts);
            for (int i = 0; i < 10; i++) {
                long c = fixture.group("search " + i);
                fixture.send(c, FIRST, i < 2 ? "needle rare" : "needle one");
                fixture.send(c, FIRST, "needle two");
            }
            for (int i = 0; i < 6; i++) {
                search.synchronize();
            }
            // Indexed documents become searchable at the next refresh, not when the bulk request returns.
            indexes.refresh(elastic.prefix() + "*");

            var two = fixture.counter.during(() -> search.search(SECOND, null, "rare", null, null, 20));
            fixture.report("search", 2, two);
            var twenty = fixture.counter.during(() -> search.search(SECOND, null, "needle", null, null, 20));
            fixture.report("search", 20, twenty);
            assertEquals(
                    2,
                    ((List<?>) search.search(SECOND, null, "rare", null, null, 20)
                                    .get("items"))
                            .size());
            assertEquals(
                    20,
                    ((List<?>) search.search(SECOND, null, "needle", null, null, 20)
                                    .get("items"))
                            .size());
            assertEquals(two, twenty, "the results are rendered as one page");
            assertTrue(total(twenty) <= HISTORY_BUDGET, twenty.toString());
        }
    }

    @Test
    void mentionsThinkingAndAttachmentLinksReadWithoutATransaction() throws Exception {
        long c = fixture.group("reads");
        var unit = fixture.unit(c);
        long turn = fixture.jdbc.queryForObject(
                "SELECT turn_id FROM message WHERE conversation_id=? AND id=?", Long.class, c, unit.get(2));
        long attachment = fixture.jdbc.queryForObject(
                "SELECT MIN(id) FROM message_attachment WHERE conversation_id=? AND message_id=?",
                Long.class,
                c,
                unit.get(1));
        int before = fixture.transactions.get();
        var mentions = fixture.counter.during(() -> fixture.queries.mentions(FIRST, c, 0, 50));
        fixture.report("mentions", 1, mentions);
        var thinking = fixture.counter.during(() -> fixture.queries.thinking(FIRST, c, turn, null));
        fixture.report("thinking", 1, thinking);
        var refresh = fixture.counter.during(() -> fixture.attachments.refresh(FIRST, c, attachment));
        fixture.report("attachment refresh", 1, refresh);
        assertEquals(before, fixture.transactions.get(), "the reads open no transaction");
    }
}
