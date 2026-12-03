package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.account.InviteService;
import com.duofolk.user.account.RegistrationRules;
import com.duofolk.user.account.UserAccountRepository;
import com.duofolk.user.auth.dto.ChallengeView;
import com.duofolk.user.mail.MailDelivery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.MarkerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

/** Public-entry orchestration owns abuse controls and delivery, never the HTTP controller. */
@Service
public class AuthenticationEntryPoints {
    private static final Logger LOG = LoggerFactory.getLogger(AuthenticationEntryPoints.class);
    private static final Marker DEV_MAIL = MarkerFactory.getMarker("DEV_MAIL");
    private final AuthService auth;
    private final UserAccountRepository accounts;
    private final EmailCodeService codes;
    private final AuthRateLimits rates;
    private final MailDelivery mail;
    private final HumanVerification verification;
    private final InviteService invites;
    private final ArithmeticVerification challenges;

    public AuthenticationEntryPoints(
            AuthService auth,
            UserAccountRepository accounts,
            EmailCodeService codes,
            AuthRateLimits rates,
            MailDelivery mail,
            HumanVerification verification) {
        this(auth, accounts, codes, rates, mail, verification, null);
    }

    public AuthenticationEntryPoints(
            AuthService auth,
            UserAccountRepository accounts,
            EmailCodeService codes,
            AuthRateLimits rates,
            MailDelivery mail,
            HumanVerification verification,
            InviteService invites) {
        this(auth, accounts, codes, rates, mail, verification, invites, null);
    }

    @Autowired
    public AuthenticationEntryPoints(
            AuthService auth,
            UserAccountRepository accounts,
            EmailCodeService codes,
            AuthRateLimits rates,
            MailDelivery mail,
            HumanVerification verification,
            InviteService invites,
            ArithmeticVerification challenges) {
        this.auth = auth;
        this.accounts = accounts;
        this.codes = codes;
        this.rates = rates;
        this.mail = mail;
        this.verification = verification;
        this.invites = invites;
        this.challenges = challenges;
    }
    /** Returns null when the deployment has disabled the built-in arithmetic challenge. */
    public ChallengeView challenge(String action, String ip) {
        if (!"emailCode".equals(action)) {
            throw new IllegalArgumentException("Unsupported human verification action");
        }
        if (challenges == null || !challenges.enabled()) {
            return null;
        }
        rates.check("challenge-ip", ip, 600);
        var issued = challenges.issue(action);
        // Development mail already exposes email codes; scripts read challenge answers the same way.
        if (mail.development()) {
            LOG.warn(
                    DEV_MAIL,
                    "DEV-CAPTCHA challenge={} answer={}",
                    issued.challenge().challengeId(),
                    issued.answer());
        }
        return issued.challenge();
    }

    public void sendCode(String email, String purpose, String language, String ip, String captcha) {
        sendCode(email, purpose, language, ip, captcha, null);
    }

    public void sendCode(String email, String purpose, String language, String ip, String captcha, String inviteCode) {
        String normalized = RegistrationRules.normalizeEmail(email);
        EmailCodeService.requirePurpose(purpose);
        verification.verify("emailCode", ip, captcha);
        if ("register".equals(purpose) && invites != null) {
            invites.check(inviteCode);
        }
        rates.check("email-ip", ip, 3600);
        rates.check("email-day", normalized, 86400);
        if ("resetPassword".equals(purpose) && !accounts.existsByEmail(normalized)) {
            throw AccountAccess.fail(ProtocolError.EMAIL_NOT_REGISTERED, "email is not registered");
        }
        String code = auth.issueEmailCode(normalized, purpose);
        try {
            mail.send(normalized, purpose, code, language);
        } catch (RuntimeException failure) {
            codes.cancel(normalized, purpose, code);
            throw failure;
        }
    }

    public AuthService.LoginResult login(String email, String password, String ip, String captcha) {
        String normalized = RegistrationRules.normalizeEmail(email);
        verification.verify("login", ip, captcha);
        rates.check("login-ip", ip, 900);
        long failures = rates.checkLoginLock(normalized);
        try {
            var result = auth.login(normalized, password);
            rates.loginSucceeded(normalized, failures);
            return result;
        } catch (ApiException failure) {
            if (failure.error().equals(ErrorCode.CREDENTIAL_INVALID)) {
                rates.loginFailed(normalized);
            }
            throw failure;
        }
    }

    public AuthService.RegistrationResult register(
            String email, String code, String password, String nickname, String language, String ip) {
        return register(email, code, password, nickname, language, ip, null);
    }

    public AuthService.RegistrationResult register(
            String email,
            String code,
            String password,
            String nickname,
            String language,
            String ip,
            String inviteCode) {
        rates.check("register-ip", ip, 3600);
        if (invites != null) {
            invites.check(inviteCode);
        }
        return auth.register(email, code, password, nickname, language, inviteCode);
    }

    public static String language(String acceptLanguage) {
        if (acceptLanguage == null) {
            return "en";
        }
        try {
            var supported = Locale.lookup(
                    Locale.LanguageRange.parse(acceptLanguage),
                    List.of(Locale.forLanguageTag("zh-CN"), Locale.ENGLISH));
            return supported == null ? "en" : supported.toLanguageTag();
        } catch (IllegalArgumentException invalid) {
            return "en";
        }
    }
}
