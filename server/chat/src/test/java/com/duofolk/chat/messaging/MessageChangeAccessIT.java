package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.ValkeyRounds.Cost;
import com.duofolk.chat.messaging.dto.CreateGroupRequest;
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
import java.util.UUID;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static com.duofolk.chat.messaging.ReadFixture.SECOND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the changes of a message cost until the reply (09 section 8.2): a recall, a deletion for oneself and a reaction.
 * Each is an HTTP request, whose authentication is added to its count; deliveries run after the measurement.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MessageChangeAccessIT {
    static final int RECALL_BUDGET = 14;
    static final int DELETE_BUDGET = 3;
    static final int REACTION_BUDGET = 9;
    /** The gateway's authentication of the request. */
    static final int AUTHENTICATION = 1;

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
        fixture.people(25);
    }

    long group(int people) {
        var others = new ArrayList<>(List.of("2", "5"));
        for (long user = 7; others.size() < people - 1; user++) {
            others.add(Long.toString(user));
        }
        return fixture.groups.create(
                FIRST, new CreateGroupRequest(UUID.randomUUID().toString(), "g", others));
    }

    Cost measure(String operation, int count, AccessCounter.Action action) throws Exception {
        fixture.runDeferred();
        fixture.defer = true;
        var cost = rounds.measure(fixture.counter, action);
        fixture.defer = false;
        fixture.runDeferred();
        cost.report(operation, count);
        return cost;
    }

    /** A message of the first person that {@code quoting} later messages quote. */
    long quoted(long conversation, int quoting) {
        long source = fixture.send(conversation, FIRST, "the source");
        for (int i = 0; i < quoting; i++) {
            fixture.send(
                    conversation,
                    SECOND,
                    new MessageContent("markdown", "quoting " + i, List.of(), List.of(), Long.toString(source)));
        }
        return source;
    }

    @Test
    void aRecallCostsTheSameWhetherOneOrTenMessagesQuoteIt() throws Exception {
        long c = group(3);
        long once = quoted(c, 1);
        long tenTimes = quoted(c, 10);
        var one = measure("recall quoted", 1, () -> fixture.messages.recall(FIRST, c, once));
        var ten = measure("recall quoted", 10, () -> fixture.messages.recall(FIRST, c, tenTimes));
        assertEquals(one, ten, "the quoting messages are changed together");
        assertTrue(ten.roundTrips() + AUTHENTICATION <= RECALL_BUDGET, ten.toString());
        assertEquals(
                "recalled",
                fixture.jdbc.queryForObject(
                        "SELECT status FROM message WHERE conversation_id=? AND id=?", String.class, c, tenTimes));
    }

    /**
     * What runs after a recall commits: the recalled message and the messages that quote it are delivered together,
     * so the statements and round trips do not grow with the quotes. Delivered one by one they were 13 statements
     * and 6 Valkey commands with one quoting message, 94 and 33 with ten. The Valkey commands still grow, inside
     * one round trip: every receiver's change stream gets one append per changed message.
     */
    @Test
    void theDeliveriesAfterARecallCostTheSameWhetherOneOrTenMessagesQuoteIt() throws Exception {
        long c = group(3);
        long once = quoted(c, 1);
        long tenTimes = quoted(c, 10);
        var one = deliveriesAfterRecall(c, once);
        var ten = deliveriesAfterRecall(c, tenTimes);
        one.report("deliveries after recall", 1);
        ten.report("deliveries after recall", 10);
        assertEquals(one.counts().mysql(), ten.counts().mysql(), ten.toString());
        assertEquals(one.mysqlRounds(), ten.mysqlRounds(), ten.toString());
        assertEquals(one.valkeyRounds(), ten.valkeyRounds(), ten.toString());
        assertEquals(0, ten.counts().http(), ten.toString());
        assertEquals(
                0,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message WHERE conversation_id = ? AND fanout_state = 0", Long.class, c),
                "every changed message is marked delivered");
    }

    Cost deliveriesAfterRecall(long conversation, long message) throws Exception {
        fixture.runDeferred();
        fixture.defer = true;
        fixture.messages.recall(FIRST, conversation, message);
        var cost = rounds.measure(fixture.counter, fixture::runDeferred);
        fixture.defer = false;
        return cost;
    }

    @Test
    void anOwnerRecallsTheirAgentsMessageWithoutAskingTheUserService() throws Exception {
        long c = fixture.group("owner recall");
        long reply = fixture.send(c, new ChatActor(ReadFixture.AGENT, UserType.AGENT, 1L), "Agent reply");
        var cost = measure("owner recall", 1, () -> fixture.messages.recall(FIRST, c, reply));
        assertEquals(0, cost.counts().http(), cost.toString());
        assertTrue(cost.roundTrips() + AUTHENTICATION <= RECALL_BUDGET, cost.toString());
    }

    @Test
    void aDeletionForOneselfIsOneStatementAndItsEvent() throws Exception {
        long c = group(3);
        long message = fixture.send(c, SECOND, "to delete");
        var cost = measure("delete for oneself", 1, () -> fixture.messages.delete(FIRST, c, message));
        assertTrue(cost.roundTrips() + AUTHENTICATION <= DELETE_BUDGET, cost.toString());
        // Repeated, it changes nothing and tells nobody.
        fixture.messages.delete(FIRST, c, message);
    }

    @Test
    void aReactionCostsTheSameInADirectConversationAndInAGroupOfTwenty() throws Exception {
        long direct = fixture.direct();
        long inDirect = fixture.send(direct, SECOND, "react to me");
        long g = group(20);
        long inGroup = fixture.send(g, SECOND, "react to me");
        var one = measure("reaction direct", 2, () -> fixture.reactions.set(FIRST, direct, inDirect, "👍", true));
        var twenty = measure("reaction group", 20, () -> fixture.reactions.set(FIRST, g, inGroup, "👍", true));
        assertEquals(0, one.counts().http(), one.toString());
        assertTrue(one.roundTrips() + AUTHENTICATION <= REACTION_BUDGET, one.toString());
        assertTrue(twenty.roundTrips() + AUTHENTICATION <= REACTION_BUDGET, twenty.toString());
        var removed = measure("reaction removed", 20, () -> fixture.reactions.set(FIRST, g, inGroup, "👍", false));
        assertTrue(removed.roundTrips() + AUTHENTICATION <= REACTION_BUDGET, removed.toString());
    }
}
