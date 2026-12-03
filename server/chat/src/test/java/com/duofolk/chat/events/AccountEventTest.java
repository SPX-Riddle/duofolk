package com.duofolk.chat.events;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.web.InternalServiceClients;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AccountEventTest {
    private final JsonMapper json = JacksonDefaults.mapper();

    @Test
    void lifecycleTargetsAndRevocationVersionsCannotBeForged() throws Exception {
        var event = (ObjectNode)
                json.readTree(Files.readString(Path.of("src/test/resources/fixtures/internal/user-event.json")));
        event.put("type", "SessionRevoked");
        event.set("data", json.valueToTree(Map.of("userId", "901", "authorizationVersion", 3)));
        assertNotNull(AccountEvent.parse(json.writeValueAsString(event), json));
        event.set("data", json.valueToTree(Map.of("userId", "901")));
        assertThrows(IllegalArgumentException.class, () -> AccountEvent.parse(json.writeValueAsString(event), json));
        event.set("data", json.valueToTree(Map.of("userId", "901", "authorizationVersion", 4)));
        assertThrows(IllegalArgumentException.class, () -> AccountEvent.parse(json.writeValueAsString(event), json));
        event.put("type", "UserDeactivated");
        event.set("data", json.valueToTree(Map.of("userId", "902")));
        assertThrows(IllegalArgumentException.class, () -> AccountEvent.parse(json.writeValueAsString(event), json));
    }

    @Test
    void publishedFixtureNormalizesIdsAndTheirMatchingVersions() throws Exception {
        var fixture = Files.readString(Path.of("src/test/resources/fixtures/internal/user-event.json"));
        var command = AccountEvent.parse(fixture, json).friendship();
        assertEquals(901, command.firstUserId());
        assertEquals(3, command.firstVersion());
        assertEquals(1, command.secondVersion());
        var reversed = json.readTree(fixture).deepCopy();
        var data = (ObjectNode) reversed.path("data");
        data.put("userId", "1842").put("friendId", "901").put("userVersion", 1).put("friendVersion", 3);
        ((ObjectNode) reversed).put("aggregateId", "1842").put("aggregateVersion", "1");
        assertEquals(
                command,
                AccountEvent.parse(json.writeValueAsString(reversed), json).friendship());
    }

    @Test
    void friendRemovalClearsOnlyTheRemoversView() throws Exception {
        var fixture = Files.readString(Path.of("src/test/resources/fixtures/internal/user-event.json"));
        assertNull(AccountEvent.parse(fixture, json).friendship().removerId());
        var removed = (ObjectNode) json.readTree(fixture.replace("FriendAdded", "FriendRemoved"));
        var data = (ObjectNode) removed.path("data");
        data.put("userId", "1842").put("friendId", "901").put("userVersion", 1).put("friendVersion", 3);
        removed.put("aggregateId", "1842").put("aggregateVersion", "1");
        var command = AccountEvent.parse(json.writeValueAsString(removed), json).friendship();
        assertFalse(command.added());
        assertEquals(1842L, command.removerId());
    }

    @Test
    void rejectsMalformedEnvelopesAndRetainsUnknownEventsWithoutInventingEffects() throws Exception {
        var fixture = Files.readString(Path.of("src/test/resources/fixtures/internal/user-event.json"));
        for (String bad : new String[] {
            fixture.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"),
            fixture.replace("\"schemaVersion\": 1", "\"schemaVersion\": 4294967297"),
            fixture.replace("\"friendVersion\": 1", "\"friendVersion\": -1"),
            fixture.replace("\"friendVersion\": 1", "\"friendVersion\": \"1\""),
            fixture.replace("\"aggregateId\": \"901\"", "\"aggregateId\": \"902\""),
            fixture.replace("2026-11-02 08:00:00", "2026-02-30 08:00:00")
        }) {
            assertThrows(IllegalArgumentException.class, () -> AccountEvent.parse(bad, json));
        }
        // A type this version does not know parses, so that it can be kept for a later version.
        assertEquals(
                "FutureAccountEvent",
                AccountEvent.parse(fixture.replace("FriendAdded", "FutureAccountEvent"), json)
                        .type());
        var oversized = json.readTree(fixture).deepCopy();
        ((ObjectNode) oversized.path("data")).put("extension", "a".repeat(1048576));
        assertThrows(
                IllegalArgumentException.class, () -> AccountEvent.parse(json.writeValueAsString(oversized), json));
    }

    @Test
    void receiptUrlHonorsRootAndNestedPrefixesWithoutDuplication() {
        assertEquals(
                "https://example.org",
                InternalServiceClients.serviceBase("https://example.org/", "").toString());
        assertEquals(
                "https://example.org/nested/chat",
                InternalServiceClients.serviceBase("https://example.org/", "/nested/chat")
                        .toString());
        assertEquals(
                "https://example.org/nested/chat",
                InternalServiceClients.serviceBase("https://example.org/nested/chat/", "/nested/chat")
                        .toString());
        assertThrows(
                IllegalArgumentException.class,
                () -> InternalServiceClients.serviceBase("https://secret@example.org", ""));
    }
}
