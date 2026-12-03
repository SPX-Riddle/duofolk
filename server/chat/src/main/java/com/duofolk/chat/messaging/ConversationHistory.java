package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.mapper.MessageRenderMapper;
import org.springframework.stereotype.Service;

import java.util.Map;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.number;

/** Conversation-scoped history windows shared by history and sync. */
@Service
public class ConversationHistory {
    private final MessageMapper messages;
    private final MessageRenderMapper renders;
    private final ConversationMessageRenderer renderer;

    public ConversationHistory(
            MessageMapper messages, MessageRenderMapper renders, ConversationMessageRenderer renderer) {
        this.messages = messages;
        this.renders = renders;
        this.renderer = renderer;
    }

    /**
     * A snapshot read without locks or a transaction. A message committed after the window was read is not in
     * this page; the client receives it as an event. The newest page is not bounded by {@code last_seq}: a message
     * raises it only once its delivery is done, and it is part of the history as soon as it is committed.
     */
    public Map<String, Object> window(long viewer, long conversation, Long after, Long before, int limit) {
        var window = renders.selectWindow(conversation, viewer);
        if (window == null) {
            throw fail("NOT_FOUND");
        }
        long lastSeq = number(window, "lastSeq");
        long expiredBefore = number(window, "expiredBeforeSeq");
        long visibleFrom = number(window, "visibleFromSeq");
        long start = Math.max(visibleFrom, expiredBefore);
        long low = after == null ? start : Math.max(start, after == Long.MAX_VALUE ? Long.MAX_VALUE : after + 1);
        long high = before == null ? Long.MAX_VALUE : before - 1;
        var raw = messages.listHistory(conversation, low, high, after != null, limit + 1);
        boolean more = raw.size() > limit;
        var scanned = raw.subList(0, Math.min(limit, raw.size()));
        var items = renderer.history(viewer, scanned);
        long scannedThrough = scanned.isEmpty()
                ? (after == null ? Math.max(0, Math.min(lastSeq, high)) : Math.min(lastSeq, Math.max(after, start - 1)))
                : scanned.getLast().getSeq();
        long rangeStart =
                scanned.isEmpty() ? scannedThrough : Math.min(scanned.getFirst().getSeq(), scannedThrough);
        long rangeEnd =
                scanned.isEmpty() ? scannedThrough : Math.max(scanned.getFirst().getSeq(), scannedThrough);
        return map(
                "items",
                items,
                "nextCursor",
                more ? Long.toString(scannedThrough) : null,
                "range",
                map("fromSeq", Long.toString(rangeStart), "toSeq", Long.toString(rangeEnd)),
                "hasMore",
                more,
                "visibleFromSeq",
                Long.toString(visibleFrom),
                "expiredBeforeSeq",
                expiredBefore == 0 ? null : Long.toString(expiredBefore));
    }
}
