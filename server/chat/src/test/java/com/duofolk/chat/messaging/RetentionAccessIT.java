package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.ValkeyRounds.Cost;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.ArrayList;
import java.util.List;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The retention cleanup removes a page of expired messages with everything attached to them, and a page of ended
 * turns, with the same statements whatever the page holds.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RetentionAccessIT {
    ReadFixture fixture;
    ValkeyRounds rounds;

    @BeforeAll
    void start() {
        fixture = new ReadFixture();
        rounds = ValkeyRounds.on(fixture.connection);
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

    int count(String sql, Object... args) {
        return fixture.jdbc.queryForObject(sql, Integer.class, args);
    }

    /**
     * A group whose messages all expired but one, {@code units} times every relation a message has (four messages
     * each) plus a forwarded record, its ended turns with them, and a turn that has not ended. Returns what the
     * cleanup cost and checks what it left.
     */
    Cost expire(int units) throws Exception {
        long group = fixture.group("retention");
        var expired = new ArrayList<Long>();
        for (int i = 0; i < units; i++) {
            expired.addAll(fixture.unit(group));
        }
        fixture.jdbc.update(
                "INSERT INTO message_forward_entry(conversation_id, message_id, entry_index, snapshot)"
                        + " VALUES (?, ?, 0, '{}'), (?, ?, 1, '{}')",
                group,
                expired.getFirst(),
                group,
                expired.getFirst());
        long open = fixture.turn(group, expired.getLast(), "queued", null);
        long kept = fixture.send(group, FIRST, "within retention");
        fixture.jdbc.update(
                "UPDATE message SET sent_at = UTC_TIMESTAMP(3) - INTERVAL 18 MONTH WHERE conversation_id=? AND id<>?",
                group,
                kept);
        fixture.jdbc.update(
                "UPDATE agent_turn SET trigger_sent_at = UTC_TIMESTAMP(3) - INTERVAL 18 MONTH,"
                        + " resolved_at = IF(turn_id = ?, NULL, UTC_TIMESTAMP(3) - INTERVAL 18 MONTH)"
                        + " WHERE conversation_id=?",
                open,
                group);
        int messages = count("SELECT COUNT(*) FROM message WHERE conversation_id=? AND id<>?", group, kept);
        int turns = count("SELECT COUNT(*) FROM agent_turn WHERE conversation_id=? AND turn_id<>?", group, open);

        var cost = rounds.measure(
                fixture.counter, () -> fixture.mappers.retention(fixture.db).clean());
        cost.report("retention: expired messages", messages);
        cost.report("retention: ended turns", turns);

        assertEquals(
                List.of(kept),
                fixture.jdbc.queryForList("SELECT id FROM message WHERE conversation_id=?", Long.class, group));
        for (String table : List.of(
                "message_reaction", "message_deletion", "message_quote", "message_forward_entry", "turn_thinking")) {
            assertEquals(0, count("SELECT COUNT(*) FROM " + table + " WHERE conversation_id=?", group), table);
        }
        assertEquals(
                0,
                count("SELECT COUNT(*) FROM message_attachment WHERE conversation_id=? AND state<>'expired'", group));
        assertEquals(
                messages,
                count(
                        "SELECT COUNT(*) FROM message_index_task t WHERE conversation_id=? AND operation='delete'"
                                + " AND NOT EXISTS(SELECT 1 FROM message m WHERE m.conversation_id=t.conversation_id"
                                + " AND m.id=t.message_id)",
                        group));
        assertEquals(
                count("SELECT seq FROM message WHERE conversation_id=? AND id=?", group, kept),
                count("SELECT expired_before_seq FROM conversation WHERE id=?", group));
        assertEquals(
                List.of(open),
                fixture.jdbc.queryForList("SELECT turn_id FROM agent_turn WHERE conversation_id=?", Long.class, group),
                "the turn that has not ended stays");
        return cost;
    }

    @Test
    void aPageOfExpiredMessagesAndTurnsCostsTheSameWhateverItHolds() throws Exception {
        var one = expire(1);
        reset();
        var five = expire(5);
        assertEquals(one.counts(), five.counts(), "twenty expired messages cost what four do");
        assertEquals(one.roundTrips(), five.roundTrips());
    }

    @Test
    void aConversationLeftWithoutMessagesIsExpiredPastItsLastNumber() {
        long direct = fixture.direct();
        fixture.send(direct, FIRST, "old");
        fixture.jdbc.update(
                "UPDATE message SET sent_at = UTC_TIMESTAMP(3) - INTERVAL 18 MONTH WHERE conversation_id=?", direct);
        long last = count("SELECT last_seq FROM conversation WHERE id=?", direct);
        fixture.mappers.retention(fixture.db).clean();
        assertEquals(0, count("SELECT COUNT(*) FROM message WHERE conversation_id=?", direct));
        assertEquals(last + 1, count("SELECT expired_before_seq FROM conversation WHERE id=?", direct));
    }
}
