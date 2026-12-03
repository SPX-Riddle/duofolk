package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.user.account.InviteService;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserAccountRepository;
import com.duofolk.user.events.UserEvents;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/** Database boundaries around registration, login and the revocation notification. */
@Service
public class AccountSessionTransactions {
    private final UserAccountRepository accounts;
    private final UserEvents events;
    private final InviteService invites;

    public AccountSessionTransactions(UserAccountRepository accounts, UserEvents events, InviteService invites) {
        this.accounts = accounts;
        this.events = events;
        this.invites = invites;
    }

    /** Registers the account; the session is issued by the coordinator after this transaction commits. */
    @Transactional
    public void register(UserAccount account, String inviteCode) {
        if (invites != null) {
            invites.claim(inviteCode, account.email(), account.id());
        }
        accounts.insert(account);
        if (events != null) {
            events.emit(
                    "UserRegistered",
                    "user",
                    account.id(),
                    account.statusVersion(),
                    Map.of("userId", Long.toString(account.id())));
        }
    }

    /**
     * The account of an e-mail under its row lock, with the pending-revocation state in the same
     * statement. The caller verifies the password against this row and issues the session afterwards.
     */
    @Transactional
    public UserAccountRepository.LockedAccount lockForLogin(String email) {
        return accounts.lockByEmail(email)
                .orElseThrow(() -> new ApiException(ErrorCode.CREDENTIAL_INVALID, "email or password is incorrect"));
    }

    @Transactional
    public void notifyRevoked(SessionRecord session, String credential) {
        if (events == null) {
            return;
        }
        events.emit(
                "SessionRevoked",
                "user",
                Long.parseLong(session.userId()),
                session.authorizationVersion(),
                Map.of(
                        "userId",
                        session.userId(),
                        "credentialId",
                        RandomCredentials.digest(credential),
                        "generation",
                        session.generation()));
    }
}
