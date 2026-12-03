package com.duofolk.chat.connection;

import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ChatTestSupport;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PresenceServiceTest {
    static final class MutableClock extends Clock {
        long millis;

        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
            return this;
        }

        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }
    }

    @Test
    void reconnectDoesNotAnnounceOfflineAndFinalDisconnectWaitsThirtySeconds() {
        var accounts = new ChatTestSupport.Accounts();
        accounts.add(1, "human", null);
        accounts.add(2, "human", null);
        accounts.friend(1, 2);
        var push = new ChatTestSupport.Push();
        var clock = new MutableClock();
        var presence = new PresenceService(push, accounts, clock);
        push.online.add(1L);
        presence.changed(1);
        assertEquals(1, push.frames.size());
        push.online.remove(1L);
        presence.changed(1);
        clock.millis = 29000;
        presence.scan();
        assertEquals(1, push.frames.size());
        push.online.add(1L);
        presence.changed(1);
        clock.millis = 31000;
        presence.scan();
        assertEquals(1, push.frames.size());
        push.online.remove(1L);
        presence.changed(1);
        clock.millis = 61000;
        presence.scan();
        assertEquals(2, push.frames.size());
        assertEquals("offline", ((Map<?, ?>) push.frames.getLast().get("data")).get("state"));
        presence.scan();
        assertEquals(2, push.frames.size());
        assertThrows(
                ApiException.class,
                () -> presence.query(new ChatActor(1, UserType.HUMAN, null), Collections.nCopies(501, "1")));
    }
}
