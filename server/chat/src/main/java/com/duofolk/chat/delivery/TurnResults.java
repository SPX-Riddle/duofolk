package com.duofolk.chat.delivery;

import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.common.core.UtcTimestamp;
import com.duofolk.common.core.protocol.ProtocolError;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static com.duofolk.chat.messaging.ChatValues.digest;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;

/** Parses the public result separately from persistence and permission checks. */
final class TurnResults {
    /** The outcomes a runtime may report; the other turn states are set by the server. */
    private static final Set<TurnState> REPORTED =
            EnumSet.of(TurnState.REPLIED, TurnState.NO_REPLY, TurnState.FAILED, TurnState.CANCELLED);

    record Result(
            TurnState outcome,
            String text,
            List<String> attachments,
            Map<String, Object> thinking,
            String model,
            Map<String, Object> error,
            String digest) {}

    private TurnResults() {}

    static Result parse(Map<String, Object> data, JsonMapper json) {
        TurnState outcome = TurnState.from(string(data, "outcome"));
        if (!REPORTED.contains(outcome)) {
            throw fail("INVALID_MESSAGE");
        }
        String text = "";
        List<String> attachments = List.of();
        if (outcome == TurnState.REPLIED) {
            var reply = object(data.get("reply"));
            if (!"markdown".equals(reply.get("format"))) {
                throw fail("INVALID_MESSAGE");
            }
            text = string(reply, "text");
            if (text.codePointCount(0, text.length()) > 16000) {
                throw fail("MESSAGE_TOO_LONG");
            }
            attachments = ids(reply.get("attachmentIds"), 6);
            if (noReply(text) || text.isBlank() && attachments.isEmpty()) {
                outcome = TurnState.NO_REPLY;
                text = "";
                attachments = List.of();
            }
        } else if (data.containsKey("reply")) {
            throw fail("INVALID_MESSAGE");
        }
        Map<String, Object> thinking = null;
        if (data.containsKey("thinking")) {
            thinking = object(data.get("thinking"));
            String body = string(thinking, "text");
            long bytes = body.getBytes(StandardCharsets.UTF_8).length;
            if (!(thinking.get("originalBytes") instanceof Number original)
                    || original.doubleValue() != original.longValue()
                    || original.longValue() < bytes
                    || bytes > 65536
                    || !(thinking.get("truncated") instanceof Boolean)) {
                throw fail("INVALID_MESSAGE");
            }
        }
        String model = data.containsKey("runtime") ? string(object(data.get("runtime")), "model") : null;
        if (model != null && model.length() > 255) {
            throw fail("INVALID_MESSAGE");
        }
        Map<String, Object> error = null;
        if (outcome == TurnState.FAILED) {
            error = object(data.get("error"));
            if (!(error.get("code") instanceof Number code)
                    || code.doubleValue() != code.intValue()
                    || Arrays.stream(ProtocolError.values()).noneMatch(value -> value.code == code.intValue())
                    || string(error, "message").isBlank()) {
                throw fail("INVALID_MESSAGE");
            }
            String message = string(error, "message");
            if (message.codePointCount(0, message.length()) > 16000) {
                throw fail("MESSAGE_TOO_LONG");
            }
        } else if (data.containsKey("error")) {
            throw fail("INVALID_MESSAGE");
        }
        try {
            UtcTimestamp.parse(string(data, "finishedAt"));
        } catch (IllegalArgumentException invalid) {
            throw fail("INVALID_MESSAGE");
        }
        // Object member order cannot turn an identical retry into an idempotency conflict.
        String digest = digest(json.writeValueAsString(canonical(data)));
        return new Result(outcome, text, attachments, thinking, model, error, digest);
    }

    static boolean noReply(String text) {
        boolean fenced = false;
        char fenceChar = 0;
        int fenceLength = 0;
        String last = "";
        boolean lastOutside = false;
        for (String line : text.strip().split("\\R", -1)) {
            String value = line.strip();
            if (value.isEmpty()) {
                continue;
            }
            int run = 0;
            char first = value.charAt(0);
            if (first == '`' || first == '~') {
                while (run < value.length() && value.charAt(run) == first) {
                    run++;
                }
            }
            boolean delimiter = run >= 3;
            lastOutside = !fenced && !delimiter;
            last = value;
            if (!fenced && delimiter) {
                fenced = true;
                fenceChar = first;
                fenceLength = run;
            } else if (fenced
                    && first == fenceChar
                    && run >= fenceLength
                    && value.substring(run).isBlank()) {
                fenced = false;
            }
        }
        if (!lastOutside) {
            return false;
        }
        if (last.length() >= 2
                && Set.of('"', '\'', '`').contains(last.charAt(0))
                && last.charAt(0) == last.charAt(last.length() - 1)) {
            last = last.substring(1, last.length() - 1).strip();
        }
        return last.equals("NO_REPLY");
    }

    static String string(Map<String, Object> map, String key) {
        if (!(map.get(key) instanceof String value)) {
            throw fail("INVALID_MESSAGE");
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?>)) {
            throw fail("INVALID_MESSAGE");
        }
        return (Map<String, Object>) value;
    }

    static List<String> ids(Object value, int max) {
        if (!(value instanceof List<?> list) || list.size() > max) {
            throw fail("INVALID_MESSAGE");
        }
        var result = new ArrayList<String>();
        for (Object item : list) {
            if (!(item instanceof String s)) {
                throw fail("INVALID_MESSAGE");
            }
            id(s);
            if (result.contains(s)) {
                throw fail("INVALID_MESSAGE");
            }
            result.add(s);
        }
        return List.copyOf(result);
    }

    private static Object canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            var result = new TreeMap<String, Object>();
            map.forEach((key, item) -> result.put(key.toString(), canonical(item)));
            return result;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(TurnResults::canonical).toList();
        }
        return value;
    }
}
