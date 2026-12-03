package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.ValkeyRounds.Cost;
import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.test.AccessCounter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What delivering costs after the commit, where no one waits but the capacity is spent: the system messages one
 * operation writes together, and an Agent's reply that can trigger no other Agent.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FanoutAccessIT {
    ReadFixture fixture;
    ValkeyRounds rounds;
    /** The transactions the last measured deliveries began. */
    int transactions;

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

    /** Runs what was deferred while the action ran, and returns what that cost. */
    Cost delivered(AccessCounter.Action action) throws Exception {
        fixture.runDeferred();
        fixture.defer = true;
        action.run();
        fixture.defer = false;
        int begun = fixture.transactions.get();
        var cost = rounds.measure(fixture.counter, fixture::runDeferred);
        transactions = fixture.transactions.get() - begun;
        return cost;
    }

    Cost notices(long conversation, int count) throws Exception {
        var notices = new ArrayList<ConversationStore.Notice>();
        for (int i = 0; i < count; i++) {
            notices.add(new ConversationStore.Notice("memberJoined", Map.of("userId", Long.toString(100 + i))));
        }
        return delivered(() -> {
            long first = fixture.sequences.reserve(conversation, count);
            fixture.db.transactions().execute(status -> fixture.db.system(conversation, first, notices));
        });
    }

    /** The group has an Agent, which a notice of a group never triggers. */
    @Test
    void theNoticesOfOneOperationAreDeliveredTogether() throws Exception {
        long group = fixture.group("notices");
        var one = notices(group, 1);
        one.report("deliver notices", 1);
        var ten = notices(group, 10);
        ten.report("deliver notices", 10);
        assertEquals(one.roundTrips(), ten.roundTrips(), "ten notices cost what one does");
        assertEquals(
                11,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message WHERE conversation_id=? AND kind='system' AND fanout_state=1"
                                + " AND seq > 1",
                        Integer.class,
                        group));
    }

    Cost reply(long conversation) throws Exception {
        long trigger = fixture.send(conversation, FIRST, "a question");
        var agent = new ChatActor(ReadFixture.AGENT, UserType.AGENT, FIRST.id());
        long turn = fixture.ids.incrementAndGet();
        return delivered(() -> fixture.db
                .transactions()
                .execute(status -> fixture.messages.appendTurn(
                        agent,
                        conversation,
                        fixture.messages.nextSeq(conversation),
                        turn,
                        trigger,
                        new MessageContent("markdown", "an answer", List.of(), List.of()))));
    }

    /** A reply in the Agent's direct conversation, and one in a group that mentions nobody, trigger no turn. */
    @Test
    void aReplyThatTriggersNoAgentOpensNoTurnTransaction() throws Exception {
        long direct = fixture.direct(1, ReadFixture.AGENT);
        var inDirect = reply(direct);
        inDirect.report("deliver Agent reply direct", 2);
        assertEquals(0, transactions, "no transaction to trigger turns");
        long group = fixture.group("reply");
        var inGroup = reply(group);
        inGroup.report("deliver Agent reply group", 4);
        assertEquals(0, transactions, "no transaction to trigger turns");
        assertTrue(inGroup.counts().mysql() <= inDirect.counts().mysql() + 1, inGroup.toString());
    }
}
