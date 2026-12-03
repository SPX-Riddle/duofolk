package com.duofolk.chat.messaging;

import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiException;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChatAccountsTest {
    /** Counts single and batch reads; in production each is one request to the user service. */
    static final class Counting extends ChatTestSupport.Accounts {
        final AtomicInteger single = new AtomicInteger();
        final AtomicInteger batches = new AtomicInteger();

        @Override
        public UserProfile profile(long id) {
            single.incrementAndGet();
            return super.profile(id);
        }

        @Override
        public Map<Long, UserProfile> profiles(Collection<Long> ids) {
            batches.incrementAndGet();
            var result = new java.util.LinkedHashMap<Long, UserProfile>();
            ids.stream().filter(users::containsKey).forEach(id -> result.put(id, users.get(id)));
            return result;
        }
    }

    @Test
    void viewingAsAnOwnedAgentReadsItsProfileWithOneBatchRequest() {
        var accounts = new Counting();
        accounts.add(1, "human", null);
        accounts.add(3, "agent", 1L);
        var owner = new ChatActor(1, UserType.HUMAN, null);
        assertEquals(3, accounts.perspective(owner, "3"));
        assertEquals(0, accounts.single.get());
        assertEquals(1, accounts.batches.get());
        assertEquals(1, accounts.perspective(owner, null));
        assertEquals(1, accounts.batches.get());
    }

    @Test
    void anotherOwnersOrAMissingAgentIsNotFound() {
        var accounts = new Counting();
        accounts.add(1, "human", null);
        accounts.add(4, "agent", 2L);
        var owner = new ChatActor(1, UserType.HUMAN, null);
        assertEquals(
                "NOT_FOUND",
                assertThrows(ApiException.class, () -> accounts.perspective(owner, "4"))
                        .error()
                        .name());
        assertEquals(
                "NOT_FOUND",
                assertThrows(ApiException.class, () -> accounts.perspective(owner, "9"))
                        .error()
                        .name());
        assertEquals(0, accounts.single.get());
    }
}
