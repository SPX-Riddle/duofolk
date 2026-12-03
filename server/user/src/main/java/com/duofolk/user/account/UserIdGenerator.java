package com.duofolk.user.account;

import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Issues user IDs, the public identity of every human and Agent, in increasing order with a
 * random step of {@link #MIN_STEP} to {@link #MAX_STEP}. IDs start at five digits and grow to six
 * or more only after the shorter range is used. An ID is never changed or reused.
 *
 * <p>A database-backed generator reserves a segment of IDs and hands them out from memory, so a
 * registration costs no statement until the segment runs out. The database still guarantees that
 * segments do not overlap; numbers left in a segment when an instance stops are never used.
 */
public class UserIdGenerator {
    static final long LAST_UNUSED = 9_999L;
    static final int MIN_STEP = 5;
    static final int MAX_STEP = 20;
    private final Sequence sequence;
    private final SecureRandom random;

    /** Advances the shared counter by a step and returns the new value. */
    @FunctionalInterface
    public interface Sequence {
        long advance(int step);
    }

    /** A single-process counter for tests and in-memory repositories. */
    public UserIdGenerator() {
        this(new AtomicLong(LAST_UNUSED)::addAndGet, new SecureRandom());
    }

    public UserIdGenerator(Sequence sequence, SecureRandom random) {
        this.sequence = sequence;
        this.random = random;
    }

    /** The counter shared by all replicas; the sequence service commits each step separately. */
    public static UserIdGenerator database(UserIdSequenceTransactions sequences) {
        return new UserIdGenerator(sequences::advance, new SecureRandom());
    }

    /** The counter shared by all replicas, read once per segment instead of once per ID. */
    public static UserIdGenerator segmented(UserIdSequenceTransactions sequences, int segmentSize) {
        if (segmentSize < MAX_STEP) {
            throw new IllegalArgumentException("A user ID segment must hold at least " + MAX_STEP + " numbers");
        }
        return new UserIdGenerator(new SegmentedSequence(sequences, segmentSize), new SecureRandom());
    }

    public long next() {
        return sequence.advance(MIN_STEP + random.nextInt(MAX_STEP - MIN_STEP + 1));
    }

    /** Holds the numbers reserved from the database and spends them in order. */
    private static final class SegmentedSequence implements Sequence {
        private final UserIdSequenceTransactions sequences;
        private final int segmentSize;
        private long issued;
        private long end;

        SegmentedSequence(UserIdSequenceTransactions sequences, int segmentSize) {
            this.sequences = sequences;
            this.segmentSize = segmentSize;
        }

        @Override
        public synchronized long advance(int step) {
            if (issued + step > end) {
                long top = sequences.grant(segmentSize);
                issued = top - segmentSize;
                end = top;
            }
            issued += step;
            return issued;
        }
    }
}
