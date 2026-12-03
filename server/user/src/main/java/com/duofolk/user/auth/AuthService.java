package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.RegistrationRules;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserAccountRepository;
import com.duofolk.user.account.UserIdGenerator;
import com.duofolk.user.account.model.AccountStatus;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;

@Service
public class AuthService {
    private final UserAccountRepository accounts;
    private final EmailCodeService emailCodes;
    private final PasswordEncoder passwords;
    private final SessionService sessions;
    private final UserIdGenerator userIds;
    private final AccountSessionCoordinator coordinator;

    public AuthService(
            UserAccountRepository accounts,
            EmailCodeService emailCodes,
            PasswordEncoder passwords,
            SessionService sessions,
            UserIdGenerator userIds,
            AccountSessionCoordinator coordinator) {
        this.accounts = accounts;
        this.emailCodes = emailCodes;
        this.passwords = passwords;
        this.sessions = sessions;
        this.userIds = userIds;
        this.coordinator = coordinator;
    }

    public String issueEmailCode(String email, String purpose) {
        String normalized = RegistrationRules.normalizeEmail(email);
        if ("register".equals(purpose) && accounts.existsByEmail(normalized)) {
            throw new ApiException(new ErrorCode(20003, "EMAIL_ALREADY_REGISTERED"), "email is already registered");
        }
        return emailCodes.issue(normalized, purpose, Instant.now());
    }

    public RegistrationResult register(String email, String code, String password, String nickname) {
        return register(email, code, password, nickname, "en");
    }

    public RegistrationResult register(String email, String code, String password, String nickname, String language) {
        return register(email, code, password, nickname, language, null);
    }

    public RegistrationResult register(
            String email, String code, String password, String nickname, String language, String inviteCode) {
        String normalized = RegistrationRules.normalizeEmail(email);
        RegistrationRules.validatePassword(password);
        String displayName = RegistrationRules.normalizeNickname(nickname);
        if (!emailCodes.verify(normalized, "register", code, Instant.now())) {
            throw new ApiException(
                    new ErrorCode(20005, "EMAIL_CODE_INCORRECT"), "email verification code is incorrect");
        }
        String hash = passwords.encode(password);
        UserAccount account =
                new UserAccount(userIds.next(), normalized, hash, displayName, "", language, AccountStatus.ACTIVE, 1);
        try {
            coordinator.register(account, inviteCode);
        } catch (DuplicateKeyException duplicate) {
            // User IDs come from a sequence, so a duplicate is a concurrent registration of the same email.
            throw new ApiException(
                    ErrorCode.fromCode(ProtocolError.EMAIL_ALREADY_REGISTERED.code), "email is already registered");
        }
        return new RegistrationResult(account, coordinator.issue(account));
    }

    public LoginResult login(String email, String password) {
        String normalized = RegistrationRules.normalizeEmail(email);
        // One locking read answers the account and whether its sessions are being revoked.
        var locked = coordinator.lockForLogin(normalized);
        UserAccount account = locked.account();
        if (password == null || !passwords.matches(password, account.passwordHash())) {
            throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "email or password is incorrect");
        }
        if (account.status() == AccountStatus.BANNED) {
            var data = new HashMap<String, Object>();
            if (account.banReason() != null) {
                data.put("reason", account.banReason());
            }
            if (account.bannedAt() != null) {
                data.put("bannedAt", account.bannedAt());
            }
            throw new ApiException(ErrorCode.fromCode(ProtocolError.ACCOUNT_BANNED.code), "Account is banned", data);
        }
        if (account.status() != AccountStatus.ACTIVE) {
            throw new ApiException(ErrorCode.fromCode(ProtocolError.USER_DEACTIVATED.code), "Account is deactivated");
        }
        if (locked.pendingAuthentication()) {
            throw RedisSessionStore.unavailable();
        }
        return new LoginResult(account, coordinator.issue(account));
    }

    public void logout(String sessionId) {
        if (sessionId != null && !sessionId.isBlank()) {
            coordinator.logout(sessionId);
        }
    }

    public UserAccount requireSession(String sessionId) {
        SessionRecord session = sessions.authenticate(sessionId, Instant.now())
                .orElseThrow(() -> new ApiException(ErrorCode.AUTH_REQUIRED, "human session is required"));
        return accounts.findById(Long.parseLong(session.userId()))
                .orElseThrow(() -> new ApiException(ErrorCode.AUTH_REQUIRED, "human session is required"));
    }

    public record RegistrationResult(UserAccount account, SessionRecord session) {}

    public record LoginResult(UserAccount account, SessionRecord session) {}
}
