package com.duofolk.chat.user;

import com.duofolk.chat.user.model.AccountStatus;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.AccountRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Checks a connection's identity against its {@link AccountRecord} with one Redis read. The user
 * service writes the record in the same step as every session, status or credential change, so it is
 * current. Only an Agent entry that is missing or fenced asks the user service, which refills it.
 */
@Component
public class AccountRecords implements AccountCheck {
    private final StringRedisTemplate redis;
    private final AccountCheck refill;
    private static final JsonMapper JSON = JacksonDefaults.mapper();

    /** The data of an Agent entry: the Agent's credential digest and status and its owner's status. */
    public record AgentEntry(
            String id,
            String ownerId,
            long statusVersion,
            AccountStatus status,
            AccountStatus ownerStatus,
            String digest) {
        public boolean active() {
            return status == AccountStatus.ACTIVE && ownerStatus == AccountStatus.ACTIVE;
        }
    }

    @Autowired
    public AccountRecords(StringRedisTemplate redis, UserServiceClient users) {
        this(redis, users::recheck);
    }

    AccountRecords(StringRedisTemplate redis, AccountCheck refill) {
        this.redis = redis;
        this.refill = refill;
    }

    @Override
    public void check(TicketAuthorization auth) {
        checkReading(auth, List.of());
    }

    /** The fields of the check and the requested fields come back from one HMGET. */
    @Override
    public Map<String, String> checkReading(TicketAuthorization auth, List<String> fields) {
        String key;
        try {
            key = AccountRecord.key(auth.subjectId());
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
        boolean human = auth.channel() == ConnectionChannel.WEB;
        var asked = new ArrayList<Object>(
                human
                        ? List.of(AccountRecord.GUARD, AccountRecord.SESSION + auth.credentialId())
                        : List.of(AccountRecord.AGENT));
        int checked = asked.size();
        asked.addAll(fields);
        List<Object> values;
        try {
            values = redis.opsForHash().multiGet(key, asked);
        } catch (DataAccessException unavailable) {
            throw unavailable();
        }
        if (human) {
            checkSession(auth, (String) values.get(0), (String) values.get(1));
        } else {
            checkAgent(auth, (String) values.getFirst());
        }
        var read = new HashMap<String, String>();
        for (int i = 0; i < fields.size(); i++) {
            if (values.get(checked + i) != null) {
                read.put(fields.get(i), (String) values.get(checked + i));
            }
        }
        return read;
    }

    /** The Agent entry and the connection's route field come back from one HMGET. */
    @Override
    public boolean current(TicketAuthorization auth, String connection) {
        if (auth.channel() != ConnectionChannel.AGENT) {
            throw invalid();
        }
        String key;
        try {
            key = AccountRecord.key(auth.subjectId());
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
        List<Object> values;
        try {
            values = redis.opsForHash().multiGet(key, List.of(AccountRecord.AGENT, AccountRecord.ROUTE + connection));
        } catch (DataAccessException unavailable) {
            throw unavailable();
        }
        checkAgent(auth, (String) values.get(0));
        return values.get(1) != null;
    }

    private void checkAgent(TicketAuthorization auth, String entry) {
        var agent = agentEntry(entry);
        if (agent == null) {
            refill.check(auth);
            return;
        }
        boolean valid = auth.credentialId().equals(agent.digest())
                && auth.subjectId().equals(agent.id())
                && Objects.equals(auth.ownerId(), agent.ownerId())
                && auth.statusVersion() == agent.statusVersion()
                && agent.active();
        if (!valid) {
            throw invalid();
        }
    }

    /** The Agent entry in a record's {@code agent} field; null when the field is missing or only a marker. */
    public static AgentEntry agentEntry(String value) {
        JsonNode data = read(value).path("data");
        if (data.isMissingNode() || data.isNull()) {
            return null;
        }
        return new AgentEntry(
                data.path("id").asText(),
                data.path("ownerId").asText(),
                data.path("statusVersion").asLong(-1),
                AccountStatus.from(data.path("status").asText()),
                AccountStatus.from(data.path("ownerStatus").asText()),
                data.path("digest").asText());
    }

    private void checkSession(TicketAuthorization auth, String guard, String stored) {
        if (guard != null && guard.startsWith("pending:")) {
            // Sessions are being revoked; the user service answers the same until it finishes.
            throw unavailable();
        }
        JsonNode session = read(stored);
        boolean valid = guard != null
                && guard.equals(session.path("generation").asText())
                && guard.equals(auth.sessionGeneration())
                && auth.subjectId().equals(session.path("userId").asText())
                && auth.statusVersion() == session.path("authorizationVersion").asLong(-1)
                && session.path("expiresAt").asLong(0) > System.currentTimeMillis();
        if (!valid) {
            throw invalid();
        }
    }

    private static JsonNode read(String value) {
        if (value == null) {
            return MissingNode.getInstance();
        }
        try {
            return JSON.readTree(value);
        } catch (JacksonException malformed) {
            throw unavailable();
        }
    }

    private static ApiException invalid() {
        return new ApiException(ErrorCode.CREDENTIAL_INVALID, "Connection authorization is no longer valid");
    }

    private static ApiException unavailable() {
        return new ApiException(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "Authentication is temporarily unavailable");
    }
}
