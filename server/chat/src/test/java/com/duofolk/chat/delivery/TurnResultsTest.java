package com.duofolk.chat.delivery;

import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.ProtocolError;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.TreeMap;

import static com.duofolk.chat.messaging.ChatValues.map;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TurnResultsTest {
    @Test
    void onlyTheFinalStandaloneControlLineSuppressesReply() {
        for (String value :
                List.of("NO_REPLY", "work\nNO_REPLY", "'NO_REPLY'", "`NO_REPLY`", "\"NO_REPLY\"", "  NO_REPLY \n")) {
            assertTrue(TurnResults.noReply(value), value);
        }
        for (String value : List.of(
                "Use NO_REPLY here",
                "NO_REPLY then text",
                "> NO_REPLY",
                "```\nNO_REPLY\n```",
                "~~~text\nNO_REPLY\n~~~",
                "```\nNO_REPLY",
                "``NO_REPLY``")) {
            assertFalse(TurnResults.noReply(value), value);
        }
    }

    @Test
    void canonicalDigestAndAttachmentOnlyReplyPreserveIntent() {
        var json = JacksonDefaults.mapper();
        var data = map(
                "outcome",
                "replied",
                "reply",
                map("format", "markdown", "text", "", "attachmentIds", List.of("12")),
                "finishedAt",
                "2026-11-03 00:00:00");
        var parsed = TurnResults.parse(data, json);
        assertEquals(TurnState.REPLIED, parsed.outcome());
        assertEquals(List.of("12"), parsed.attachments());
        assertEquals(
                parsed.digest(), TurnResults.parse(new TreeMap<>(data), json).digest());
        data.put("reply", map("format", "markdown", "text", "prefix\nNO_REPLY", "attachmentIds", List.of("12")));
        assertEquals(TurnState.NO_REPLY, TurnResults.parse(data, json).outcome());
        assertTrue(TurnResults.parse(data, json).attachments().isEmpty());
    }

    @Test
    void malformedResultsAreBusinessErrorsAndThinkingUsesUtf8Bytes() {
        var json = JacksonDefaults.mapper();
        var data = map(
                "outcome",
                "failed",
                "error",
                map("code", 30010, "message", "failed"),
                "finishedAt",
                "2026-11-03T00:00:00Z");
        assertThrows(ApiException.class, () -> TurnResults.parse(data, json));
        data.put("finishedAt", "2026-11-03 00:00:00");
        data.put("thinking", map("text", "😀", "truncated", false, "originalBytes", 1));
        assertThrows(ApiException.class, () -> TurnResults.parse(data, json));
        data.put("error", map("code", ProtocolError.RUNTIME_NOT_FOUND.code, "message", "failed"));
        data.put("thinking", map("text", "😀", "truncated", false, "originalBytes", 4));
        assertEquals("😀", TurnResults.parse(data, json).thinking().get("text"));
        data.put("error", map("code", ProtocolError.RUNTIME_CRASHED.code, "message", "x".repeat(16001)));
        assertThrows(ApiException.class, () -> TurnResults.parse(data, json));
    }

    @Test
    void onlyTheFourProtocolOutcomesAreAccepted() {
        var json = JacksonDefaults.mapper();
        var dropped = map("outcome", "dropped", "reason", "queueFull", "finishedAt", "2026-11-03 00:00:00");
        assertThrows(ApiException.class, () -> TurnResults.parse(dropped, json));
        var cancelled = map("outcome", "cancelled", "finishedAt", "2026-11-03 00:00:00");
        assertEquals(TurnState.CANCELLED, TurnResults.parse(cancelled, json).outcome());
        cancelled.put("reason", "queueFull");
        assertEquals(TurnState.CANCELLED, TurnResults.parse(cancelled, json).outcome());
    }
}
