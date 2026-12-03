package com.duofolk.user.account;

import java.util.Collection;
import java.util.Optional;

public interface UserAccountRepository {
    /** An account whose credential change is being applied; login must wait for it to finish. */
    record LockedAccount(UserAccount account, boolean pendingAuthentication) {}

    boolean existsByEmail(String email);

    Optional<UserAccount> findByEmail(String email);

    Optional<UserAccount> findById(long id);

    Optional<UserAccount> lockById(long id);

    /**
     * Locks the account's user row together with the other users' rows, in ID order and in one statement, then
     * reads the account; for a change that also writes those users' rows. It must be the first statement of its
     * transaction, so that the read sees what the previous holders of the locks committed.
     */
    Optional<UserAccount> lockAmong(long id, Collection<Long> others);

    /**
     * The account of an e-mail under its row lock, with whether a credential change is pending. One
     * statement answers both questions, so login needs no second read for the revocation state.
     */
    Optional<LockedAccount> lockByEmail(String email);

    boolean hasPendingAuthentication(long id);

    void insert(UserAccount account);
}
