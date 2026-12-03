package com.duofolk.user.connection;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.account.model.UserType;
import com.duofolk.user.agent.model.AgentStatus;
import com.duofolk.user.api.TicketAuthorization;
import com.duofolk.user.auth.CredentialAuthentication;
import com.duofolk.user.auth.RedisSessionStore;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Objects;

@Component
public class TicketAuthority {
    private final CredentialAuthentication authentication;
    private final RedisSessionStore sessions;

    public TicketAuthority(CredentialAuthentication authentication, RedisSessionStore sessions) {
        this.authentication = authentication;
        this.sessions = sessions;
    }

    /**
     * Binds a ticket to the request's own authentication. The gateway authenticated this request and
     * signed its identity, so no credential is checked here and no recheck is needed.
     */
    public TicketAuthorization authorize(CurrentIdentity identity, String channel) {
        UserType type = switch (identity.subjectType()) {
            case HUMAN -> UserType.HUMAN;
            case AGENT -> UserType.AGENT;
            case ADMIN -> null;
        };
        if (type == null || !Objects.equals(channel, channelOf(type))) {
            throw new ApiException(
                    ErrorCode.fromCode(ProtocolError.CREDENTIAL_NOT_ALLOWED.code),
                    "Credential does not match WebSocket channel");
        }
        if (identity.credentialId() == null || !identity.credentialId().matches("[a-f0-9]{64}")) {
            throw invalid();
        }
        boolean human = type == UserType.HUMAN;
        if (human
                && (identity.sessionGeneration() == null
                        || identity.sessionGeneration().isBlank())) {
            throw invalid();
        }
        if (!human && (identity.ownerId() == null || !identity.ownerId().matches("[0-9]{1,19}"))) {
            throw invalid();
        }
        return new TicketAuthorization(
                identity.subjectId(),
                type.value(),
                identity.ownerId(),
                identity.credentialId(),
                identity.statusVersion(),
                human ? identity.sessionGeneration() : null,
                channel);
    }

    public void recheck(TicketAuthorization grant) {
        UserType type = grant == null ? null : UserType.from(grant.subjectType());
        if (type == null
                || !Objects.equals(grant.channel(), channelOf(type))
                || grant.credentialId() == null
                || !grant.credentialId().matches("[a-f0-9]{64}")) {
            throw invalid();
        }
        if (type == UserType.HUMAN) {
            sessions.getByDigest(grant.subjectId(), grant.credentialId())
                    .filter(s -> s.userId().equals(grant.subjectId())
                            && s.authorizationVersion() == grant.statusVersion()
                            && s.generation().equals(grant.sessionGeneration()))
                    .orElseThrow(TicketAuthority::invalid);
            return;
        }
        try {
            var agent = authentication.agent(grant.subjectId(), grant.credentialId());
            boolean allowed = agent != null
                    && Long.toString(agent.getId()).equals(grant.subjectId())
                    && Long.toString(agent.getOwnerId()).equals(grant.ownerId())
                    && agent.getStatusVersion() == grant.statusVersion()
                    && agent.getStatus() == AgentStatus.ACTIVE
                    && agent.getOwnerStatus() == AccountStatus.ACTIVE;
            if (!allowed) {
                throw invalid();
            }
        } catch (DataAccessException failure) {
            throw new ApiException(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "Authentication is temporarily unavailable");
        }
    }

    public void activity(TicketAuthorization grant) {
        recheck(grant);
        if (UserType.from(grant.subjectType()) == UserType.HUMAN
                && !sessions.renewByDigest(
                        grant.subjectId(),
                        grant.credentialId(),
                        grant.sessionGeneration(),
                        Instant.now(),
                        sessions.sessionIdleTimeout())) {
            throw invalid();
        }
    }

    /** Humans connect on the web channel and Agents on the agent channel. */
    private static String channelOf(UserType type) {
        if (type == null) {
            return null;
        }
        return type == UserType.HUMAN ? "web" : "agent";
    }

    static ApiException invalid() {
        return new ApiException(ErrorCode.CREDENTIAL_INVALID, "Ticket authorization is no longer valid");
    }
}
