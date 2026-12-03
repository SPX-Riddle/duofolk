package com.duofolk.user.connection;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.Product;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.api.TicketAuthorization;
import com.duofolk.user.auth.AuthRateLimits;
import com.duofolk.user.auth.RandomCredentials;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

@Service
public class ConnectionTicketService {
    private final ScriptedRedis redis;
    private final TicketAuthority authority;
    private final AuthRateLimits rates;
    private final JsonMapper json = JacksonDefaults.mapper();

    public ConnectionTicketService(ScriptedRedis redis, TicketAuthority authority, AuthRateLimits rates) {
        this.redis = redis;
        this.authority = authority;
        this.rates = rates;
    }

    /** Issues a ticket for the request's own authentication; it is not checked again here. */
    public IssuedTicket issue(CurrentIdentity identity, String channel) {
        channel(channel);
        var authorization = authority.authorize(identity, channel);
        return store(authorization);
    }

    private IssuedTicket store(TicketAuthorization authorization) {
        rates.check("ws-ticket", authorization.credentialId(), 60);
        String raw = RandomCredentials.create(Product.TICKET_PREFIX);
        Instant expires = Instant.now().plusSeconds(30);
        var ticket = new StoredTicket(authorization, expires.toEpochMilli());
        Boolean stored = redis.execute(c -> c.template()
                .opsForValue()
                .setIfAbsent(key(raw), json.writeValueAsString(ticket), Duration.ofSeconds(30)));
        if (!Boolean.TRUE.equals(stored)) {
            throw new ApiException(ErrorCode.UNAVAILABLE, "Please retry ticket issuance");
        }
        return new IssuedTicket(raw, expires);
    }

    public TicketAuthorization consume(String raw, String channel, Instant now) {
        channel(channel);
        if (raw == null || raw.length() > 128 || !raw.startsWith(Product.TICKET_PREFIX)) {
            throw TicketAuthority.invalid();
        }
        String value = redis.execute(c -> c.evalString("""
            local value = redis.call('GET', KEYS[1])
            if not value then return nil end
            if cjson.decode(value).authorization.channel ~= ARGV[1] then return nil end
            redis.call('DEL', KEYS[1])
            return value
            """, List.of(key(raw)), channel));
        if (value == null) {
            throw TicketAuthority.invalid();
        }
        var stored = json.readValue(value, StoredTicket.class);
        if (stored.expiresAt() <= now.toEpochMilli()) {
            throw TicketAuthority.invalid();
        }
        authority.recheck(stored.authorization());
        return stored.authorization();
    }

    private static void channel(String channel) {
        if (channel == null || !Set.of("web", "agent").contains(channel)) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid WebSocket channel");
        }
    }

    static String key(String raw) {
        return "user:ws-ticket:" + RandomCredentials.digest(raw);
    }

    private record StoredTicket(TicketAuthorization authorization, long expiresAt) {}

    public record IssuedTicket(String ticket, Instant expiresAt) {
        @Override
        public String toString() {
            return "IssuedTicket[ticket=redacted, expiresAt=" + expiresAt + "]";
        }
    }
}
