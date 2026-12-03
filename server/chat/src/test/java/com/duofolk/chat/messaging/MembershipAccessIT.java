package com.duofolk.chat.messaging;

import com.duofolk.chat.ChatTestDb;
import com.duofolk.chat.conversation.ValkeyConversationSequences;
import com.duofolk.chat.events.RecordingReceipts;
import com.duofolk.chat.messaging.dto.CreateGroupRequest;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.common.test.AccessCounter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the membership operations of 09 section 8.2 send to MySQL, Valkey and the user service on their request
 * path. Each account call of the fake counts as one HTTP request, as one batch request does in production.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MembershipAccessIT {
    /** 09 section 8.2: creating a group of three. */
    static final int CREATE_BUDGET = 10;
    /** 09 section 8.2: inviting N people, whatever N is. */
    static final int INVITE_BUDGET = 11;
    /** The first person's friends who are not part of the fixture's own data. */
    static final long EXTRA_FIRST = 100;

    static final long EXTRA_LAST = 140;

    /**
     * 09 section 8.2 gives no number of its own for one account event; this is the chat side of "accepting a
     * friend request until the direct conversation shows" (28 for both services together) left for one event.
     */
    static final int FRIENDSHIP_EVENT_BUDGET = 12;

    ReadFixture fixture;
    CountingAccounts accounts;
    ChatTestDb.AccountEvents events;
    /** Deliveries scheduled by a commit; production runs them on the fanout workers, off the request path. */
    final List<Runnable> held = new ArrayList<>();

    /** Account reads as the production port makes them: one request per call, whatever it asks for. */
    final class CountingAccounts extends ChatTestSupport.Accounts {
        @Override
        public UserProfile profile(long id) {
            fixture.counter.http();
            return super.profile(id);
        }

        @Override
        public Map<Long, UserProfile> profiles(Collection<Long> ids) {
            fixture.counter.http();
            var result = new LinkedHashMap<Long, UserProfile>();
            ids.forEach(id -> result.put(id, users.get(id)));
            return result;
        }

        @Override
        public Map<Long, UserProfile> displayProfiles(Collection<Long> ids) {
            return profiles(ids);
        }

        @Override
        public boolean friends(long a, long b) {
            fixture.counter.http();
            return super.friends(a, b);
        }

        @Override
        public Set<Long> friendsAmong(long user, Collection<Long> peers) {
            fixture.counter.http();
            return peers.stream().filter(peer -> super.friends(user, peer)).collect(Collectors.toSet());
        }

        @Override
        public Map<Long, List<Long>> friendIds(Collection<Long> users) {
            fixture.counter.http();
            return super.friendIds(users);
        }

        @Override
        public Map<Long, String> remarks(Map<Long, Long> peers) {
            fixture.counter.http();
            return super.remarks(peers);
        }

        @Override
        public Map<Long, String> remarksOf(long user, Collection<Long> peers) {
            fixture.counter.http();
            return super.remarksOf(user, peers);
        }
    }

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
        accounts = new CountingAccounts();
        fixture.accounts.users.forEach((id, profile) -> accounts.users.put(id, profile));
        accounts.relations.addAll(fixture.accounts.relations);
        for (long id = EXTRA_FIRST; id <= EXTRA_LAST; id++) {
            accounts.add(id, "human", null);
            accounts.friend(1, id);
        }
        held.clear();
        fixture.mappers.beans.addBean("fanout", holdingFanout());
        var turns = new ChatTestSupport.Turns();
        var sequences =
                new ValkeyConversationSequences(fixture.redis, fixture.mappers.sequenceMapper, Duration.ofDays(7));
        // Summary updates run off the request path in production; here they wait with the deliveries.
        fixture.groups = fixture.mappers.groupService(fixture.db, accounts, turns, sequences, held::add);
        var creation = fixture.mappers.creation(fixture.ids::incrementAndGet, fixture.db.json, accounts, sequences);
        events = fixture.mappers.accountEvents(
                fixture.db, fixture.groups, turns, new ChatTestSupport.Push(), creation, new RecordingReceipts());
    }

    MessageFanout holdingFanout() {
        return new MessageFanout(
                fixture.db,
                fixture.mappers.messages,
                fixture.mappers.members,
                fixture.mappers.deletions,
                fixture.view,
                fixture.mappers.renderer(fixture.view),
                fixture.inbox,
                fixture.mappers.beans.getBeanProvider(TurnBridge.class),
                fixture.mappers.beans.getBeanProvider(ConversationQueries.class),
                new SimpleMeterRegistry()) {
            @Override
            public void changed(long conversation, long message) {
                ChatValues.afterCommit(() -> held.add(() -> deliver(conversation, message)));
            }

            @Override
            public void changedAll(long conversation, List<Long> changed) {
                ChatValues.afterCommit(() -> held.add(() -> deliverChanged(conversation, changed)));
            }

            @Override
            public void created(
                    MessageDO row,
                    ConversationMessageView.SentQuotes quotes,
                    List<com.duofolk.chat.conversation.entity.ConversationMemberDO> visible) {
                ChatValues.afterCommit(() -> held.add(() -> deliver(row.getConversationId(), row.getId())));
            }

            @Override
            public void createdNotices(long conversation, List<Long> notices) {
                ChatValues.afterCommit(() -> held.add(() -> deliverNotices(conversation, notices)));
            }
        };
    }

    /** Measures an operation on its request path, then what its held deliveries send after it returned. */
    AccessCounter.Counts measure(String operation, int count, AccessCounter.Action action) throws Exception {
        held.clear();
        var used = fixture.counter.during(action);
        fixture.report(operation, count, used);
        var later = fixture.counter.during(() -> {
            var pending = new ArrayList<>(held);
            held.clear();
            pending.forEach(Runnable::run);
        });
        fixture.report(operation + " (deliveries after commit)", count, later);
        return used;
    }

    static List<String> people(int count) {
        return LongStream.range(EXTRA_FIRST, EXTRA_FIRST + count)
                .mapToObj(Long::toString)
                .toList();
    }

    static long total(AccessCounter.Counts counts) {
        return counts.mysql() + counts.valkey() + counts.http();
    }

    AccessCounter.Counts create(int invitees) throws Exception {
        var request = new CreateGroupRequest(UUID.randomUUID().toString(), "group", people(invitees));
        return measure("create group of", invitees + 1, () -> fixture.groups.create(FIRST, request));
    }

    /** A group of the first and second person whose sequence counter has started, as any group in use. */
    long group() throws Exception {
        long group = fixture.groups.create(
                FIRST, new CreateGroupRequest(UUID.randomUUID().toString(), "group", List.of("2")));
        fixture.groups.invite(FIRST, group, List.of("5"));
        held.forEach(Runnable::run);
        held.clear();
        return group;
    }

    AccessCounter.Counts invite(int invitees) throws Exception {
        long group = group();
        var used = measure("invite", invitees, () -> fixture.groups.invite(FIRST, group, people(invitees)));
        assertEquals(
                invitees + 3,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM conversation_member WHERE conversation_id=?", Long.class, group));
        return used;
    }

    @Test
    void creatingAGroupCostsTheSameForThreeAndTwentyPeople() throws Exception {
        int before = fixture.transactions.get();
        var three = create(2);
        var twenty = create(19);
        assertEquals(before + 2, fixture.transactions.get(), "one transaction each");
        assertEquals(three, twenty, "creation does not grow with its members");
        assertTrue(total(three) <= CREATE_BUDGET, three.toString());
    }

    @Test
    void aRepeatedCreationReturnsItsGroup() throws Exception {
        var request = new CreateGroupRequest(UUID.randomUUID().toString(), "group", people(2));
        long created = fixture.groups.create(FIRST, request);
        var again = measure("repeated creation", 3, () -> assertEquals(created, fixture.groups.create(FIRST, request)));
        assertEquals(1, fixture.jdbc.queryForObject("SELECT COUNT(*) FROM chat_group", Long.class), again.toString());
    }

    @Test
    void invitingCostsTheSameForOneAndTenPeople() throws Exception {
        int before = fixture.transactions.get();
        var one = invite(1);
        var ten = invite(10);
        // Each invite() also creates its group and adds one member before it measures.
        assertEquals(before + 6, fixture.transactions.get(), "one transaction each");
        assertEquals(one, ten, "an invitation does not grow with its invitees");
        assertTrue(total(ten) <= INVITE_BUDGET, ten.toString());
    }

    @Test
    void theOtherGroupOperationsCommitInOneTransaction() throws Exception {
        long group = group();
        fixture.groups.invite(FIRST, group, people(10));
        held.forEach(Runnable::run);
        int before = fixture.transactions.get();
        measure("rename", 1, () -> fixture.groups.rename(FIRST, group, "renamed"));
        measure("remove a member", 1, () -> fixture.groups.remove(FIRST, group, EXTRA_FIRST, true));
        measure("leave", 1, () -> fixture.groups.leave(ReadFixture.SECOND, group, null));
        measure("dissolve", 1, () -> fixture.groups.dissolve(FIRST, group));
        assertEquals(before + 4, fixture.transactions.get(), "one transaction each");
    }

    static String friendAdded(String event, long user, long friend, long version) {
        return """
                {"eventId": "%s", "type": "FriendAdded", "schemaVersion": 1, "aggregateType": "user",
                 "aggregateId": "%d", "aggregateVersion": "%d", "occurredAt": "2026-11-02 08:00:00",
                 "data": {"userId": "%d", "friendId": "%d", "userVersion": %d, "friendVersion": %d}}
                """.formatted(event, user, version, user, friend, version, version);
    }

    /** Applies an event as the consumer does and checks that it took exactly one transaction. */
    AccessCounter.Counts event(String operation, String body) throws Exception {
        int before = fixture.transactions.get();
        var used = measure(operation, 1, () -> events.apply(UUID.randomUUID().toString(), body));
        assertEquals(before + 1, fixture.transactions.get(), operation + " commits in one transaction");
        return used;
    }

    @Test
    void aFriendshipEventCreatesTheDirectConversationInOneTransaction() throws Exception {
        var created = event("friendship event, new direct conversation", friendAdded("added", 1, EXTRA_FIRST, 1));
        assertEquals(
                1,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM conversation"
                                + " WHERE kind='direct' AND first_user_id=1 AND second_user_id=?",
                        Long.class,
                        EXTRA_FIRST));
        var existing = event(
                "friendship event, existing direct conversation, counter started",
                friendAdded("again", 1, EXTRA_FIRST, 2));
        var steady = event("friendship event, existing direct conversation", friendAdded("third", 1, EXTRA_FIRST, 3));
        assertEquals(
                3,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message m JOIN conversation c ON c.id = m.conversation_id"
                                + " WHERE c.kind='direct' AND c.first_user_id=1 AND c.second_user_id=?",
                        Long.class,
                        EXTRA_FIRST));
        assertTrue(total(created) <= FRIENDSHIP_EVENT_BUDGET, created.toString());
        assertTrue(total(existing) <= FRIENDSHIP_EVENT_BUDGET, existing.toString());
        assertTrue(total(steady) <= FRIENDSHIP_EVENT_BUDGET, steady.toString());
    }

    static String agentCreated(String event, long agent, long owner) {
        return """
                {"eventId": "%s", "type": "AgentCreated", "schemaVersion": 1, "aggregateType": "agent",
                 "aggregateId": "%d", "aggregateVersion": "1", "occurredAt": "2026-11-02 08:00:00",
                 "data": {"agentId": "%d", "ownerId": "%d"}}
                """.formatted(event, agent, agent, owner);
    }

    @Test
    void aNotificationEventWritesTheOwnersSystemConversationInOneTransaction() throws Exception {
        var first =
                event("first notification event", agentCreated(UUID.randomUUID().toString(), 3, 1));
        // The new conversation numbered its notice itself, so the second one starts its counter from the database.
        var next = event(
                "notification event, counter started",
                agentCreated(UUID.randomUUID().toString(), 3, 1));
        var steady = event("notification event", agentCreated(UUID.randomUUID().toString(), 3, 1));
        assertEquals(
                List.of(1L, 2L, 3L),
                fixture.jdbc.queryForList(
                        "SELECT m.seq FROM message m JOIN conversation c ON c.id = m.conversation_id"
                                + " WHERE c.kind='system' AND c.first_user_id=1 ORDER BY m.seq",
                        Long.class));
        assertTrue(total(first) <= FRIENDSHIP_EVENT_BUDGET, first.toString());
        assertTrue(total(next) <= FRIENDSHIP_EVENT_BUDGET, next.toString());
        assertTrue(total(steady) <= FRIENDSHIP_EVENT_BUDGET, steady.toString());
    }

    /**
     * Accepting a friend request publishes {@code FriendRequestAccepted} (a notice to the requester) and
     * {@code FriendAdded} (the direct conversation with its notice). The chat side of 09 section 8.2's "accepting a
     * friend request until the direct conversation shows" is these two events and the delivery of the second.
     */
    @Test
    void acceptingAFriendRequestCreatesTheDirectConversationWithOneTransactionPerEvent() throws Exception {
        var accepted = event("friend request accepted", """
                {"eventId": "%s", "type": "FriendRequestAccepted", "schemaVersion": 1, "aggregateType": "friendRequest",
                 "aggregateId": "77", "aggregateVersion": "2", "occurredAt": "2026-11-02 08:00:00",
                 "data": {"requestId": "77", "fromId": "%d", "toId": "1"}}
                """.formatted(UUID.randomUUID(), EXTRA_FIRST + 1));
        var added = event("friend added", friendAdded(UUID.randomUUID().toString(), 1, EXTRA_FIRST + 1, 1));
        assertTrue(total(added) <= FRIENDSHIP_EVENT_BUDGET, added.toString());
        assertTrue(total(accepted) <= FRIENDSHIP_EVENT_BUDGET, accepted.toString());
    }
}
