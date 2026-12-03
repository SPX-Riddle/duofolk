package com.duofolk.chat.conversation;

import com.duofolk.chat.conversation.mapper.ConversationSequenceMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sequence counters in this process for tests without Valkey. Each call reads what the database has used, in one
 * statement for all the conversations it numbers, and hands out numbers above both that and the counter, so rows a
 * test writes by other means never collide. {@link #clear} forgets the counters as a Valkey that lost them would:
 * a number handed out but not yet stored can then be handed out again.
 */
public final class MemorySequences implements ConversationSequences {
    private final ConversationSequenceMapper mapper;
    private final Map<Long, Long> counters = new ConcurrentHashMap<>();

    public MemorySequences(ConversationSequenceMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public long next(long conversationId) {
        return reserve(conversationId, 1);
    }

    @Override
    public long reserve(long conversationId, int count) {
        return reserveEach(Map.of(conversationId, count)).get(conversationId);
    }

    @Override
    public synchronized Map<Long, Long> reserveEach(Map<Long, Integer> counts) {
        var used = new HashMap<Long, Long>();
        mapper.highestUsed(new ArrayList<>(counts.keySet()))
                .forEach(row -> used.merge(row.conversationId(), row.highest(), Math::max));
        var first = new LinkedHashMap<Long, Long>();
        counts.forEach((id, count) -> {
            long top = Math.max(counters.getOrDefault(id, 0L), used.getOrDefault(id, 0L)) + count;
            counters.put(id, top);
            first.put(id, top - count + 1);
        });
        return first;
    }

    /** Every call already starts above what the database used; recovery only forgets the counter. */
    @Override
    public synchronized void recover(long conversationId) {
        counters.remove(conversationId);
    }

    /** Forgets every counter, as a Valkey that lost them would. */
    public void clear() {
        counters.clear();
    }
}
