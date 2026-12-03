package com.duofolk.user.account;

import com.duofolk.user.account.mapper.UserIdSequenceMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserIdSequenceTransactions {
    private final UserIdSequenceMapper sequences;

    public UserIdSequenceTransactions(UserIdSequenceMapper sequences) {
        this.sequences = sequences;
    }

    /** A short separate transaction keeps the row lock brief. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public long advance(int step) {
        sequences.advance(step);
        return sequences.selectValue();
    }

    /** Reserves {@code size} numbers and returns the highest; the caller may leave unused ones behind. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public long grant(int size) {
        sequences.advance(size);
        return sequences.selectValue();
    }
}
