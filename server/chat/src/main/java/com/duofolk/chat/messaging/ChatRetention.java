package com.duofolk.chat.messaging;

import com.duofolk.chat.delivery.mapper.TurnThinkingMapper;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.mapper.ChatRetentionMapper;
import com.duofolk.chat.messaging.model.RowKey;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * Removes what is past retention, page by page: each page of expired messages, and each page of ended turns whose
 * trigger expired, costs the same statements however many rows it holds (09 section 5.4).
 */
@Service
public class ChatRetention {
    static final int PAGE = 1000;
    /** Pages of each kind per run; the cleanup runs every minute. */
    static final int PAGES = 50;

    private final ConversationStore db;
    private final ChatRetentionMapper retention;
    private final TurnThinkingMapper thinking;

    public ChatRetention(ConversationStore db, ChatRetentionMapper retention, TurnThinkingMapper thinking) {
        this.db = db;
        this.retention = retention;
        this.thinking = thinking;
    }

    public void clean() {
        thinking.deleteBefore(db.thinkingRetentionDays());
        for (int pages = 0; pages < PAGES; pages++) {
            var rows = retention.listExpiredMessages(db.messageCutoff(), PAGE);
            if (!rows.isEmpty()) {
                deleteMessages(rows);
            }
            if (rows.size() < PAGE) {
                break;
            }
        }
        for (int pages = 0; pages < PAGES; pages++) {
            var turns = retention.listExpiredTurns(db.messageCutoff(), PAGE);
            if (!turns.isEmpty()) {
                retention.deleteTurns(turns);
            }
            if (turns.size() < PAGE) {
                break;
            }
        }
    }

    /**
     * One transaction, so that a page goes with its attachments, reactions and the conversations' expiry marks or
     * not at all. It locks nothing beforehand: an expired message is no longer read, changed or delivered.
     */
    private void deleteMessages(List<MessageDO> rows) {
        var conversations = new LinkedHashSet<Long>();
        var turns = new LinkedHashSet<RowKey>();
        for (var row : rows) {
            conversations.add(row.getConversationId());
            if (row.getTurnId() != null) {
                turns.add(new RowKey(row.getConversationId(), row.getTurnId()));
            }
        }
        db.transactions().executeWithoutResult(status -> retention.deleteMessages(rows, conversations, turns));
    }
}
