package com.duofolk.user.auth;

import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserAccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** Orders registration, login and logout around Redis; the database boundaries live in a proxied bean. */
@Component
public class AccountSessionCoordinator {
    private static final Logger LOG = LoggerFactory.getLogger(AccountSessionCoordinator.class);
    private final SessionService sessions;
    private final AccountSessionTransactions transactions;

    public AccountSessionCoordinator(SessionService sessions, AccountSessionTransactions transactions) {
        this.sessions = sessions;
        this.transactions = transactions;
    }

    public void register(UserAccount account) {
        register(account, null);
    }

    public void register(UserAccount account, String inviteCode) {
        transactions.register(account, inviteCode);
    }

    public void logout(String credential) {
        var existing = sessions.authenticate(credential, Instant.now());
        sessions.revoke(credential);
        if (existing.isEmpty()) {
            return;
        }
        var session = existing.get();
        // Redis deletion is authoritative. A failed notification must never restore the session.
        try {
            transactions.notifyRevoked(session, credential);
        } catch (RuntimeException unavailable) {
            LOG.warn("Session revoked; disconnect notification could not be persisted", unavailable);
        }
    }

    /** The account under its row lock; the session is issued by the caller once this returns. */
    public UserAccountRepository.LockedAccount lockForLogin(String email) {
        return transactions.lockForLogin(email);
    }

    /** Creates the session after the account's transaction committed; its script checks the guard. */
    public SessionRecord issue(UserAccount verified) {
        return sessions.create(Long.toString(verified.id()), verified.authVersion(), Instant.now());
    }
}
