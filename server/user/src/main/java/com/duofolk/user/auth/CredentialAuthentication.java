package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.Product;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.account.model.UserType;
import com.duofolk.user.agent.mapper.AgentCredentialMapper;
import com.duofolk.user.agent.model.AgentStatus;
import com.duofolk.user.api.AuthenticatedSubject;
import com.duofolk.user.api.AuthenticationRequest;
import com.duofolk.user.auth.entity.CredentialSubjectRow;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
public class CredentialAuthentication {
    private final SessionService sessions;
    private final AgentCredentialMapper credentials;
    private final AuthRateLimits rates;
    private final AgentCredentialCache cache;
    private final RedisSessionStore redisSessions;

    public CredentialAuthentication(SessionService sessions, AgentCredentialMapper credentials, AuthRateLimits rates) {
        this(sessions, credentials, rates, null, null);
    }

    @Autowired
    public CredentialAuthentication(
            SessionService sessions,
            AgentCredentialMapper credentials,
            AuthRateLimits rates,
            AgentCredentialCache cache,
            RedisSessionStore redisSessions) {
        this.sessions = sessions;
        this.credentials = credentials;
        this.rates = rates;
        this.cache = cache;
        this.redisSessions = redisSessions;
    }

    public AuthenticatedSubject authenticate(AuthenticationRequest request) {
        if (request.credential() == null
                || request.credential().isBlank()
                || request.credential().length() > 512) {
            throw new ApiException(ErrorCode.AUTH_REQUIRED, "Credential is required");
        }
        String digest = RandomCredentials.digest(request.credential());
        Instant now = Instant.now();
        if ("humanSession".equals(request.kind())) {
            SessionRecord session = session(request, now);
            return new AuthenticatedSubject(
                    session.userId(),
                    UserType.HUMAN.value(),
                    null,
                    digest,
                    session.authorizationVersion(),
                    session.generation());
        }
        String agentId = agentId(request.credential());
        if (!("agentToken".equals(request.kind()) || "agentUninstall".equals(request.kind())) || agentId == null) {
            throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Invalid credential");
        }
        try {
            var subject = agent(agentId, digest, request.httpRequest() ? slot(agentId) : null, now);
            if (subject == null) {
                throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Invalid credential");
            }
            if (!"agentUninstall".equals(request.kind())) {
                requireActive(subject.getStatus());
                requireActive(subject.getOwnerStatus());
            }
            return new AuthenticatedSubject(
                    Long.toString(subject.getId()),
                    UserType.AGENT.value(),
                    Long.toString(subject.getOwnerId()),
                    digest,
                    subject.getStatusVersion());
        } catch (DataAccessException unavailable) {
            throw new ApiException(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "Authentication is temporarily unavailable");
        }
    }

    /** An active request is read, renewed and counted against the user's HTTP limit by one script. */
    private SessionRecord session(AuthenticationRequest request, Instant now) {
        if (request.active() && request.httpRequest() && rates != null && redisSessions != null) {
            String owner = RedisSessionStore.owner(request.credential());
            if (owner != null) {
                var slot = rates.userSlot("authenticated", owner, 60);
                var limited = redisSessions.touchLimited(
                        request.credential(),
                        now,
                        redisSessions.sessionIdleTimeout(),
                        slot.key(now),
                        slot.remainingMillis(now));
                if (limited.isEmpty()) {
                    throw new ApiException(ErrorCode.AUTH_REQUIRED, "Session has expired");
                }
                slot.enforce(limited.get().count(), now);
                return limited.get().session();
            }
        }
        var session = (request.active()
                        ? sessions.authenticateActive(request.credential(), now)
                        : sessions.authenticate(request.credential(), now))
                .orElseThrow(() -> new ApiException(ErrorCode.AUTH_REQUIRED, "Session has expired"));
        limit(request, session.userId());
        return session;
    }

    /** Agent and owner state for this Agent's token digest; the cache is fenced by every status change. */
    public CredentialSubjectRow agent(String agentId, String digest) {
        return agent(agentId, digest, null, Instant.now());
    }

    private CredentialSubjectRow agent(String agentId, String digest, AuthRateLimits.Slot slot, Instant now) {
        if (cache != null) {
            var charged = cache.authenticate(agentId, digest, slot, now);
            if (charged != null) {
                return charged;
            }
        }
        var subject = credentials.authenticate(digest);
        if (subject != null && Long.toString(subject.getId()).equals(agentId)) {
            if (slot != null) {
                rates.charge(slot);
            }
            return subject;
        }
        return null;
    }

    /** The Agent ID of a token {@code dfa_<agentId>_<secret>}, or null for any other value. */
    static String agentId(String token) {
        int start = Product.AGENT_TOKEN_PREFIX.length();
        int end = token.startsWith(Product.AGENT_TOKEN_PREFIX) ? token.indexOf('_', start) : -1;
        String id = end > start ? token.substring(start, end) : null;
        return id != null && id.matches("[0-9]{1,19}") ? id : null;
    }

    private AuthRateLimits.Slot slot(String userId) {
        return rates == null ? null : rates.userSlot("authenticated", userId, 60);
    }

    private void limit(AuthenticationRequest request, String userId) {
        if (request.httpRequest() && rates != null) {
            rates.chargeUser("authenticated", userId, 60);
        }
    }

    private static void requireActive(AgentStatus status) {
        if (status == AgentStatus.ACTIVE) {
            return;
        }
        throw failure(status == AgentStatus.BANNED);
    }

    private static void requireActive(AccountStatus status) {
        if (status == AccountStatus.ACTIVE) {
            return;
        }
        throw failure(status == AccountStatus.BANNED);
    }

    private static ApiException failure(boolean banned) {
        var code = banned ? ProtocolError.ACCOUNT_BANNED : ProtocolError.USER_DEACTIVATED;
        return new ApiException(ErrorCode.fromCode(code.code), "Account is not active");
    }
}
