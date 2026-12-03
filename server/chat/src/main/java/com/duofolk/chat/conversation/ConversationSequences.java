package com.duofolk.chat.conversation;

import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Hands out the sequence numbers of a conversation's messages, the one entry every writer of messages uses: user
 * and system messages, Agent replies and notifications (09 section 6).
 *
 * <p>A number is unique and increasing within its conversation. It may leave a gap (an insert that failed after
 * taking it) and a lower number may commit shortly after a higher one, so callers never count messages or decide
 * completeness from these numbers. Taking a number is not part of any database transaction and holds no row lock.
 *
 * <p>Take numbers before opening the transaction that inserts the messages, never inside one: a number costs a
 * Valkey round trip, and the database read of an uninitialized counter is a statement of its own. A number that
 * is taken and then not used stays a gap.
 *
 * <p>A conversation being created does not take numbers here: its creation transaction numbers its first messages
 * 1..N and writes {@code last_seq = N} with the row. Its counter does not exist yet and later starts above that
 * {@code last_seq}. Taking numbers for a conversation before its row commits would hand out 1..N twice.
 *
 * <p>When Valkey or the database cannot answer, the methods throw a Spring {@code DataAccessException} that HTTP
 * and WebSocket answer as the retryable {@code UNAVAILABLE}; there is no fallback to locking the conversation row.
 *
 * <p>A counter can go back when Valkey loses recent writes (a restart, a failover), and then hands out numbers the
 * conversation already used. The insert finds that out:
 *
 * <ul>
 *   <li>A duplicate of {@code uq_message_sequence} ({@code (conversation_id, seq)}): call {@link #recover} once,
 *       take new numbers and retry the insert once. A second collision fails the operation.
 *   <li>A duplicate of {@code uq_message_request}: the same request was sent again. Do not recover; read the stored
 *       message and answer as 09 section 5.3 rule 6 says (the original result, or {@code IDEMPOTENCY_CONFLICT}
 *       for a different digest).
 * </ul>
 *
 * <p>Tell the two apart by the key name MySQL reports in the duplicate key error.
 */
public interface ConversationSequences {
    /** The next number of the conversation: one Valkey round trip, plus one statement for a missing counter. */
    long next(long conversationId);

    /**
     * Sends the command that takes the next number and returns without waiting for it; {@code getAsLong()} waits.
     * Another Valkey command sent meanwhile shares the round trip, as the check of a send frame does (09 section
     * 6.2 rule 3). A missing counter is initialized when the number is read, at the cost {@link #next} names.
     */
    default LongSupplier start(long conversationId) {
        long next = next(conversationId);
        return () -> next;
    }

    /**
     * Takes {@code count} consecutive numbers at once and returns the first, at the cost of {@link #next}; for
     * writing several messages together.
     */
    long reserve(long conversationId, int count);

    /**
     * Takes a range of consecutive numbers in each of several conversations and returns each range's first
     * number. One Valkey round trip when every counter exists; otherwise one statement for all missing counters
     * and one more round trip.
     */
    Map<Long, Long> reserveEach(Map<Long, Integer> counts);

    /**
     * Raises the counter above the highest number stored for the conversation. Called once after an insert
     * collided with the {@code (conversation_id, seq)} key because the counter lost recent writes; the caller then
     * takes a new number and retries once. Costs one statement and one Valkey round trip.
     */
    void recover(long conversationId);
}
