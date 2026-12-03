package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.mapper.ConversationListMapper;
import com.duofolk.chat.messaging.model.MessageKind;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.user.model.AccountStatus;
import com.duofolk.common.core.protocol.ProtocolLimits;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.preview;

/**
 * Builds conversation summaries for a page with a fixed number of queries, without locks: each member's newest
 * visible message, their unread counts, and the groups' names and member counts are each read once for the page.
 */
@Service
public class ConversationSummaries {
    private final ConversationStore db;
    private final ConversationListMapper lists;

    public ConversationSummaries(ConversationStore db, ConversationListMapper lists) {
        this.db = db;
        this.lists = lists;
    }

    /** Rows from {@link ConversationListMapper#listForUser}; peers are display profiles by direct conversation. */
    public List<Map<String, Object>> summaries(
            long viewer, List<Map<String, Object>> rows, Map<Long, Map<String, Object>> peers) {
        if (rows.isEmpty()) {
            return List.of();
        }
        var ids = new ArrayList<Long>();
        var groupIds = new ArrayList<Long>();
        for (var row : rows) {
            ids.add(number(row, "id"));
            if ("group".equals(row.get("kind"))) {
                groupIds.add(number(row, "id"));
            }
        }
        var latest = new HashMap<Long, MessageDO>();
        lists.listLatest(List.of(viewer), ids, db.messageCutoff())
                .forEach(message -> latest.put(message.getConversationId(), message));
        var unread = new HashMap<Long, Integer>();
        unread(List.of(viewer), ids).forEach(count -> unread.put(number(count, "conversationId"), unread(count)));
        var groups = groups(groupIds);
        var result = new ArrayList<Map<String, Object>>();
        for (var row : rows) {
            long id = number(row, "id");
            result.add(summary(row, latest.get(id), peers.get(id), groups.get(id), unread.getOrDefault(id, 0)));
        }
        return result;
    }

    /**
     * Summaries of one conversation for several members, from rows of {@link ConversationListMapper#listForMembers},
     * with the same queries however many members there are. {@code known} is a message the caller already holds
     * and {@code knownDeleters} who deleted it; when it is the newest message, it replaces the read of the newest
     * messages, and a member who cannot see it is left out.
     */
    public Map<Long, Map<String, Object>> summariesOf(
            List<Map<String, Object>> rows,
            Map<Long, Map<String, Object>> peers,
            MessageDO known,
            Set<Long> knownDeleters) {
        if (rows.isEmpty()) {
            return Map.of();
        }
        var first = rows.getFirst();
        long id = number(first, "id");
        var users = rows.stream().map(row -> number(row, "userId")).toList();
        // A message just written may be newer than last_seq, which follows the receipt.
        boolean knownNewest = known != null && known.getSeq() >= number(first, "lastSeq");
        var latest = new HashMap<Long, MessageDO>();
        if (!knownNewest) {
            lists.listLatest(users, List.of(id), db.messageCutoff())
                    .forEach(message -> latest.put(message.getViewerId(), message));
        }
        var unread = new HashMap<Long, Integer>();
        unread(users, List.of(id)).forEach(count -> unread.put(number(count, "userId"), unread(count)));
        var group = "group".equals(first.get("kind")) ? groups(List.of(id)).get(id) : null;
        var result = new HashMap<Long, Map<String, Object>>();
        for (var row : rows) {
            long viewer = number(row, "userId");
            MessageDO recent = latest.get(viewer);
            if (knownNewest) {
                boolean visible = known.getSeq() >= number(row, "visibleFromSeq")
                        && known.getSentAt().isAfter(db.messageCutoff())
                        && !knownDeleters.contains(viewer);
                if (!visible) {
                    continue;
                }
                recent = known;
            }
            result.put(viewer, summary(row, recent, peers.get(viewer), group, unread.getOrDefault(viewer, 0)));
        }
        return result;
    }

    private List<Map<String, Object>> unread(List<Long> users, List<Long> conversations) {
        return lists.listUnread(users, conversations, db.messageCutoff(), ProtocolLimits.MAX_UNREAD);
    }

    private static int unread(Map<String, Object> count) {
        return (int) number(count, "unread");
    }

    private Map<Long, Map<String, Object>> groups(List<Long> ids) {
        var groups = new HashMap<Long, Map<String, Object>>();
        if (!ids.isEmpty()) {
            lists.listGroups(ids).forEach(group -> groups.put(number(group, "id"), group));
        }
        return groups;
    }

    private Map<String, Object> summary(
            Map<String, Object> row,
            MessageDO recent,
            Map<String, Object> peer,
            Map<String, Object> group,
            int unread) {
        // last_seq is raised after a receipt, so the newest message may already be past it.
        long lastSeq = Math.max(number(row, "lastSeq"), recent == null ? 0 : recent.getSeq());
        long readSeq = number(row, "readSeq");
        Map<String, Object> messagePreview = null;
        if (recent != null) {
            boolean recalled = recent.getStatus() != MessageStatus.NORMAL;
            String body = "";
            if (!recalled) {
                var content = db.json.readTree(recent.getContent());
                body = content.path("text").asText(content.path("type").asText());
            }
            messagePreview = map(
                    "seq",
                    Long.toString(recent.getSeq()),
                    "senderId",
                    recent.getSenderId() == null ? null : Long.toString(recent.getSenderId()),
                    "kind",
                    recent.getKind() == MessageKind.SYSTEM ? "system" : "user",
                    "status",
                    recalled ? "recalled" : "normal",
                    "preview",
                    preview(body, 160),
                    "sentAt",
                    recent.getSentAt());
        }
        var value = map(
                "id",
                Long.toString(number(row, "id")),
                "kind",
                row.get("kind"),
                "lastSeq",
                Long.toString(lastSeq),
                "readSeq",
                Long.toString(readSeq),
                "unread",
                unread,
                "lastMessage",
                messagePreview);
        long mentioned = Math.max(number(row, "lastMentionSeq"), number(row, "lastMentionAllSeq"));
        if (mentioned > readSeq && mentioned >= number(row, "visibleFromSeq")) {
            value.put("hasUnreadMention", true);
        }
        if (peer != null) {
            value.put("peer", peer);
            // A deactivated peer's direct conversation stays readable but takes no new messages.
            if (AccountStatus.DEACTIVATED.value().equals(peer.get("status"))) {
                value.put("status", "readOnly");
            }
        }
        if (group != null) {
            value.put("name", group.get("name"));
            value.put("status", group.get("status"));
            value.put("memberCount", number(group, "members"));
        }
        return value;
    }

    private static long number(Map<String, Object> row, String key) {
        return row.get(key) instanceof Number n ? n.longValue() : 0;
    }
}
