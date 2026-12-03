package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static com.duofolk.chat.messaging.ReadFixture.LATE;
import static com.duofolk.chat.messaging.ReadFixture.SECOND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A send's conditional insert and the membership changes it races: a change that writes a row the insert checks
 * commits entirely before or after it, and a group send does not wait for the conversation row, which every delivery
 * updates.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SendLocksIT {
    /** Long enough for a send that is not blocked to finish, much shorter than the lock wait timeout. */
    static final long BLOCKED_MILLIS = 1500;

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

    Future<MessageService.Committed> sendLater(long conversation, ChatActor sender) {
        var request = new SendMessageRequest(
                UUID.randomUUID().toString(),
                Instant.now(),
                new MessageContent("markdown", "racing", List.of(), List.of()));
        return CompletableFuture.supplyAsync(() -> fixture.messages.send(sender, conversation, request, false));
    }

    /** Another connection's transaction that keeps what {@code sql} locks until it is committed. */
    Connection holding(String sql, long conversation) throws Exception {
        var connection = fixture.source.getConnection();
        connection.setAutoCommit(false);
        try (var statement = connection.prepareStatement(sql)) {
            statement.setLong(1, conversation);
            statement.execute();
        }
        return connection;
    }

    static void assertBlocked(Future<?> send) throws Exception {
        assertThrows(TimeoutException.class, () -> send.get(BLOCKED_MILLIS, TimeUnit.MILLISECONDS));
    }

    static String refusal(Future<?> send) throws Exception {
        var failure = assertThrows(ExecutionException.class, () -> send.get(30, TimeUnit.SECONDS));
        return assertInstanceOf(ApiException.class, failure.getCause()).error().name();
    }

    /** A group this message service has sent to once, so it knows the conversation is a group. */
    long group(String name) {
        long group = fixture.group(name);
        fixture.send(group, FIRST, "the first message");
        return group;
    }

    long count(String sql, long conversation) {
        return fixture.jdbc.queryForObject(sql, Long.class, conversation);
    }

    @Test
    void aGroupSendDoesNotWaitForTheConversationRowButADirectSendDoes() throws Exception {
        long group = group("unlocked");
        // The delivery after it updates the conversation row; it waits in the fixture.
        fixture.defer = true;
        try (var held = holding("SELECT id FROM conversation WHERE id = ? FOR UPDATE", group)) {
            sendLater(group, SECOND).get(BLOCKED_MILLIS, TimeUnit.MILLISECONDS);
            held.commit();
        }
        fixture.defer = false;
        fixture.runDeferred();
        long direct = fixture.direct();
        try (var held = holding("SELECT id FROM conversation WHERE id = ? FOR UPDATE", direct)) {
            var send = sendLater(direct, SECOND);
            assertBlocked(send);
            held.commit();
            send.get(30, TimeUnit.SECONDS);
        }
    }

    /** The sender's removal is writing their member row: the send waits for it and is then refused. */
    @Test
    void aSendWaitsForTheSendersRemovalAndIsRefusedAfterIt() throws Exception {
        long group = group("removed");
        var removal = holding("DELETE FROM conversation_member WHERE conversation_id = ? AND user_id = 5", group);
        var send = sendLater(group, LATE);
        assertBlocked(send);
        removal.commit();
        removal.close();
        assertEquals("NOT_MEMBER", refusal(send));
        assertEquals(0, count("SELECT COUNT(*) FROM message WHERE conversation_id = ? AND sender_id = 5", group));
    }

    /** Dissolving writes the chat_group row: the send waits for it and is then refused. */
    @Test
    void aSendWaitsForTheGroupsDissolutionAndIsRefusedAfterIt() throws Exception {
        long group = group("dissolved");
        var dissolution = holding("UPDATE chat_group SET status = 'dissolved' WHERE conversation_id = ?", group);
        var send = sendLater(group, SECOND);
        assertBlocked(send);
        dissolution.commit();
        dissolution.close();
        assertEquals("FORBIDDEN", refusal(send));
    }

    /** A removal of a member the message mentions waits as well: the mention is checked on their member row. */
    @Test
    void aMentioningSendWaitsForTheMentionedMembersRemoval() throws Exception {
        long group = group("mentioned");
        var removal = holding("DELETE FROM conversation_member WHERE conversation_id = ? AND user_id = 5", group);
        var request = new SendMessageRequest(
                UUID.randomUUID().toString(),
                Instant.now(),
                new MessageContent("markdown", "@5", List.of("5"), List.of()));
        var send = CompletableFuture.supplyAsync(() -> fixture.messages.send(SECOND, group, request, false));
        assertBlocked(send);
        removal.commit();
        removal.close();
        assertEquals("NOT_FOUND", refusal(send));
    }

    /** A group send's insert that has not committed yet; {@link #commit()} lets it commit. */
    final class HeldSend {
        final CountDownLatch inserted = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CompletableFuture<Void> done;

        HeldSend(long group, ChatActor sender) {
            done = CompletableFuture.runAsync(() -> fixture.db.transactions().executeWithoutResult(status -> {
                var row = new MessageDO();
                row.setConversationId(group);
                row.setId(fixture.ids.incrementAndGet());
                row.setSeq(fixture.sequences.next(group));
                row.setSenderId(sender.id());
                row.setSenderType(UserType.HUMAN);
                row.setContent("{\"format\":\"markdown\",\"text\":\"held\",\"mentions\":[],\"attachments\":[]}");
                row.setMentions("[]");
                row.setRequestKind("message");
                row.setClientRequestId(UUID.randomUUID().toString());
                row.setRequestDigest("held");
                row.setSentAt(Instant.now());
                var sent = fixture.mappers.messages.insertReadingMembers(row, false, false, List.of(), true);
                assertEquals(1, sent.getFirst().getInserted());
                inserted.countDown();
                await(release);
            }));
            await(inserted);
        }

        void commit() throws Exception {
            release.countDown();
            done.get(30, TimeUnit.SECONDS);
        }
    }

    /**
     * The other way round: a send's insert that has not committed yet holds the sender's member row, so removing
     * the sender waits for it, and the message is entirely before the removal.
     */
    @Test
    void aRemovalOfTheSenderWaitsForTheirSendInProgress() throws Exception {
        long group = group("in progress");
        var held = new HeldSend(group, LATE);
        var removal = CompletableFuture.runAsync(() -> fixture.groups.remove(FIRST, group, LATE.id(), true));
        assertBlocked(removal);
        held.commit();
        removal.get(30, TimeUnit.SECONDS);
        assertEquals(1, count("SELECT COUNT(*) FROM message WHERE conversation_id = ? AND sender_id = 5", group));
        assertEquals(
                0, count("SELECT COUNT(*) FROM conversation_member WHERE conversation_id = ? AND user_id = 5", group));
    }

    /** A send's insert in progress holds the chat_group row, so dissolving the group waits for it. */
    @Test
    void aDissolutionWaitsForASendInProgress() throws Exception {
        long group = group("dissolving");
        var held = new HeldSend(group, SECOND);
        var dissolution = CompletableFuture.runAsync(() -> fixture.groups.dissolve(FIRST, group));
        assertBlocked(dissolution);
        held.commit();
        dissolution.get(30, TimeUnit.SECONDS);
        assertEquals(1, count("SELECT COUNT(*) FROM message WHERE conversation_id = ? AND sender_id = 2", group));
        assertEquals(
                1, count("SELECT COUNT(*) FROM chat_group WHERE conversation_id = ? AND status = 'dissolved'", group));
    }

    static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
