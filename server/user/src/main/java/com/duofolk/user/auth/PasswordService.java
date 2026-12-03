package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.account.RegistrationRules;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserAccountRepository;
import com.duofolk.user.account.mapper.HumanAccountMapper;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.events.UserEvents;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.Objects;
import java.util.UUID;

@Service
public class PasswordService {
    private final UserAccountRepository accounts;
    private final AuthenticationMutations mutations;
    private final PasswordEncoder passwords;
    private final EmailCodeService codes;
    private final HumanVerification verification;
    private final AuthRateLimits rates;
    private final HumanAccountMapper humans;
    private final SessionService sessions;
    private final UserEvents events;

    public PasswordService(
            UserAccountRepository accounts,
            AuthenticationMutations mutations,
            PasswordEncoder passwords,
            EmailCodeService codes,
            HumanVerification verification,
            AuthRateLimits rates,
            HumanAccountMapper humans,
            SessionService sessions,
            UserEvents events) {
        this.accounts = accounts;
        this.mutations = mutations;
        this.passwords = passwords;
        this.codes = codes;
        this.verification = verification;
        this.rates = rates;
        this.humans = humans;
        this.sessions = sessions;
        this.events = events;
    }

    public void change(long userId, String session, String oldPassword, String newPassword) {
        RegistrationRules.validatePassword(newPassword);
        sessions.authenticate(session, Instant.now())
                .filter(s -> s.userId().equals(Long.toString(userId)))
                .orElseThrow(() -> new ApiException(ErrorCode.AUTH_REQUIRED, "Session has expired"));
        var account = accounts.findById(userId)
                .orElseThrow(() -> new ApiException(ErrorCode.AUTH_REQUIRED, "User not found"));
        if (oldPassword == null || !passwords.matches(oldPassword, account.passwordHash())) {
            throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Incorrect password");
        }
        write(account, passwords.encode(newPassword), session);
    }

    public void reset(String email, String code, String newPassword, String ip, String captcha) {
        String normalized = RegistrationRules.normalizeEmail(email);
        RegistrationRules.validatePassword(newPassword);
        verification.verify("passwordReset", ip, captcha);
        rates.check("password-reset-ip", ip, 900);
        if (!codes.verify(normalized, "resetPassword", code, Instant.now())) {
            throw AccountAccess.fail(ProtocolError.EMAIL_CODE_INCORRECT, "Incorrect verification code");
        }
        var account = accounts.findByEmail(normalized)
                .orElseThrow(
                        () -> new ApiException(ErrorCode.CREDENTIAL_INVALID, "Account credentials are not available"));
        write(account, passwords.encode(newPassword), null);
    }

    private void write(UserAccount verified, String encoded, String keepSession) {
        mutations.change(verified.id(), UUID.randomUUID().toString(), keepSession, current -> {
            if (!Objects.equals(current.passwordHash(), verified.passwordHash())
                    || current.status() == AccountStatus.DEACTIVATED) {
                throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Account credentials changed");
            }
            humans.updatePassword(current.id(), encoded);
            var data = new HashMap<String, Object>();
            data.put("userId", Long.toString(current.id()));
            data.put("authorizationVersion", current.authVersion() + 1);
            if (keepSession != null) {
                data.put("retainedCredentialId", RandomCredentials.digest(keepSession));
            }
            events.emit("SessionRevoked", "user", current.id(), current.authVersion() + 1, data);
        });
    }
}
