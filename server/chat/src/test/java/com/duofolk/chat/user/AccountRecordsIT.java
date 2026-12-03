package com.duofolk.chat.user;

import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.redis.AccountRecord;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reads records in the format the user service writes (RedisSessionStore, AgentCredentialCache). */
class AccountRecordsIT {
    @Test
    void checksSessionsAndAgentsWithOneReadAndRefillsOnlyMissingAgentEntries() {
        DockerRequirement.check();
        try (var container = IntegrationContainers.valkey()) {
            container.start();
            try (var redis =
                    TestRedis.connect("redis://" + container.getHost() + ":" + container.getMappedPort(6379))) {
                var hash = redis.template().opsForHash();
                var refills = new AtomicInteger();
                var records = new AccountRecords(redis.template(), auth -> refills.incrementAndGet());
                long future = System.currentTimeMillis() + 60_000;

                String human = AccountRecord.key("7");
                var web = new TicketAuthorization(
                        "7", UserType.HUMAN, null, "d1", 2, "active:2:g", ConnectionChannel.WEB);
                hash.put(human, AccountRecord.GUARD, "active:2:g");
                hash.put(human, AccountRecord.SESSION + "d1", session("7", "active:2:g", 2, future));
                assertDoesNotThrow(() -> records.check(web));
                hash.put(human, AccountRecord.GUARD, "pending:op");
                assertCode("AUTH_SERVICE_UNAVAILABLE", () -> records.check(web));
                hash.put(human, AccountRecord.GUARD, "active:3:h");
                assertCode("CREDENTIAL_INVALID", () -> records.check(web));
                hash.put(human, AccountRecord.GUARD, "active:2:g");
                hash.put(human, AccountRecord.SESSION + "d1", session("7", "active:2:g", 2, 1));
                assertCode("CREDENTIAL_INVALID", () -> records.check(web));
                hash.delete(human, AccountRecord.SESSION + "d1");
                assertCode("CREDENTIAL_INVALID", () -> records.check(web));

                String agentKey = AccountRecord.key("9");
                var agent = new TicketAuthorization("9", UserType.AGENT, "7", "d2", 4, null, ConnectionChannel.AGENT);
                records.check(agent);
                assertEquals(1, refills.get(), "A missing entry asks the user service");
                hash.put(agentKey, AccountRecord.AGENT, "{\"a\":4,\"b\":1}");
                records.check(agent);
                assertEquals(2, refills.get(), "A fenced entry asks the user service");
                hash.put(agentKey, AccountRecord.AGENT, agentEntry("active", "active", "d2"));
                records.check(agent);
                assertEquals(2, refills.get());
                hash.put(agentKey, AccountRecord.AGENT, agentEntry("active", "banned", "d2"));
                assertCode("CREDENTIAL_INVALID", () -> records.check(agent));
                hash.put(agentKey, AccountRecord.AGENT, agentEntry("active", "active", "other"));
                assertCode("CREDENTIAL_INVALID", () -> records.check(agent));
                assertEquals(2, refills.get());

                // A wakeup reads the entry and the connection's route together; a replaced connection has none.
                hash.put(agentKey, AccountRecord.AGENT, agentEntry("active", "active", "d2"));
                hash.put(agentKey, AccountRecord.ROUTE + "live", "{}");
                assertTrue(records.current(agent, "live"));
                assertFalse(records.current(agent, "replaced"));
                hash.put(agentKey, AccountRecord.AGENT, agentEntry("banned", "active", "d2"));
                assertCode("CREDENTIAL_INVALID", () -> records.current(agent, "live"));
                hash.delete(agentKey, AccountRecord.AGENT);
                assertTrue(records.current(agent, "live"));
                assertEquals(3, refills.get(), "A missing entry asks the user service");

                // A check reads other fields in its HMGET (FrameCheckAccessIT counts it); a missing one is absent.
                hash.put(human, AccountRecord.SESSION + "d1", session("7", "active:2:g", 2, future));
                hash.put(human, "inboxSeq", "41");
                assertEquals(Map.of("inboxSeq", "41"), records.checkReading(web, List.of("inboxSeq", "absent")));
                hash.put(human, AccountRecord.GUARD, "active:3:h");
                assertCode("CREDENTIAL_INVALID", () -> records.checkReading(web, List.of("inboxSeq")));
                hash.put(agentKey, AccountRecord.AGENT, agentEntry("active", "active", "d2"));
                assertEquals(
                        Map.of(AccountRecord.ROUTE + "live", "{}"),
                        records.checkReading(agent, List.of(AccountRecord.ROUTE + "live")));
                hash.put(agentKey, AccountRecord.AGENT, agentEntry("active", "active", "other"));
                assertCode("CREDENTIAL_INVALID", () -> records.checkReading(agent, List.of()));
            }
        }
    }

    private static String session(String user, String generation, long version, long expiresAt) {
        return ("{\"userId\":\"%s\",\"generation\":\"%s\",\"authorizationVersion\":%d,"
                        + "\"createdAt\":1,\"lastActiveAt\":1,\"expiresAt\":%d}")
                .formatted(user, generation, version, expiresAt);
    }

    private static String agentEntry(String status, String ownerStatus, String digest) {
        return ("{\"a\":4,\"b\":1,\"data\":{\"id\":9,\"ownerId\":7,\"status\":\"%s\",\"statusVersion\":4,"
                        + "\"ownerStatus\":\"%s\",\"ownerStatusVersion\":1,\"digest\":\"%s\"}}")
                .formatted(status, ownerStatus, digest);
    }

    private static void assertCode(String code, Executable action) {
        assertEquals(code, assertThrows(ApiException.class, action).error().name());
    }
}
