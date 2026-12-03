package com.duofolk.chat.messaging;

import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.conversation.entity.ConversationDO;
import com.duofolk.chat.conversation.mapper.ConversationMapper;
import com.duofolk.chat.conversation.mapper.ConversationMemberMapper;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.delivery.mapper.TurnThinkingMapper;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.mapper.ConversationListMapper;
import com.duofolk.chat.messaging.mapper.MessageForwardEntryMapper;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.messaging.model.RowKey;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.model.AccountStatus;
import com.duofolk.common.core.protocol.ProtocolLimits;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.limit;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.text;

@Service
public class ConversationQueries implements AutoCloseable {
    private final ConversationStore db;
    private final ChatAccounts accounts;
    private final AttachmentService attachments;
    private final TurnBridge turns;
    private final ConversationMessageView view;
    private final ConversationSummaries summaries;
    private final ConversationHistory history;
    private final ConversationMapper conversations;
    private final ConversationMemberMapper members;
    private final MessageMapper messages;
    private final MessageForwardEntryMapper forwardEntries;
    private final TurnThinkingMapper thinking;
    private final ConversationListMapper lists;
    /** Lazy: notifications read conversation views through this class. */
    private final ObjectProvider<ConversationNotifications> notifications;

    private final ExecutorService followUps = Executors.newVirtualThreadPerTaskExecutor();
    /** Where a read tells the reader's other tabs, after the reply; tests run it in place. */
    private Executor afterReply = followUps;

    public ConversationQueries(
            ConversationStore db,
            ChatAccounts accounts,
            AttachmentService attachments,
            TurnBridge turns,
            ConversationMessageView view,
            ConversationSummaries summaries,
            ConversationHistory history,
            ConversationMapper conversations,
            ConversationMemberMapper members,
            MessageMapper messages,
            MessageForwardEntryMapper forwardEntries,
            TurnThinkingMapper thinking,
            ConversationListMapper lists,
            ObjectProvider<ConversationNotifications> notifications) {
        this.db = db;
        this.notifications = notifications;
        this.accounts = accounts;
        this.attachments = attachments;
        this.turns = turns;
        this.view = view;
        this.summaries = summaries;
        this.history = history;
        this.conversations = conversations;
        this.members = members;
        this.messages = messages;
        this.forwardEntries = forwardEntries;
        this.thinking = thinking;
        this.lists = lists;
    }

    public Map<String, Object> history(
            ChatActor actor, long conversation, String asAgent, Long after, Long before, int limit) {
        long viewer = accounts.perspective(actor, asAgent);
        limit(limit);
        if (after != null && before != null || after != null && after < 0 || before != null && before < 1) {
            throw fail("INVALID_ARGUMENT");
        }
        return history.window(viewer, conversation, after, before, limit);
    }

    public Map<String, Object> message(long conversation, long viewer, long message) {
        return view.message(conversation, viewer, message);
    }

    /** A page of messages and turn states for one viewer, read together; see {@link ConversationMessageRenderer}. */
    public ConversationMessageRenderer.Views views(long viewer, Collection<RowKey> messages, Collection<RowKey> turns) {
        return view.views(viewer, messages, turns);
    }

    public Map<String, Object> record(
            ChatActor actor, long conversation, long message, String asAgent, String cursor, int limit) {
        actor.human();
        long viewer = accounts.perspective(actor, asAgent);
        var value = message(conversation, viewer, message);
        if (value == null
                || !MessageStatus.NORMAL.value().equals(value.get("status"))
                || !(value.get("content") instanceof Map<?, ?> content)
                || !content.containsKey("record")) {
            throw fail("NOT_FOUND");
        }
        return new MessageForwarding(messages, forwardEntries, accounts, attachments, db.json)
                .page(conversation, message, cursor, limit);
    }

    public Map<String, Object> list(ChatActor actor, String asAgent, String cursor, String q, int limit) {
        long viewer = accounts.perspective(actor, asAgent);
        limit(limit);
        if (q != null) {
            text(q, 0, 200);
        }
        long millis = Long.MAX_VALUE;
        long before = Long.MAX_VALUE;
        if (cursor != null) {
            try {
                var parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split(":");
                if (parts.length != 3 || Long.parseLong(parts[0]) != viewer) {
                    throw fail("INVALID_ARGUMENT");
                }
                millis = Long.parseLong(parts[1]);
                before = Long.parseLong(parts[2]);
            } catch (IllegalArgumentException malformed) {
                throw fail("INVALID_ARGUMENT");
            }
        }
        Instant time = millis == Long.MAX_VALUE ? Instant.parse("2038-01-19T03:14:07Z") : Instant.ofEpochMilli(millis);
        boolean searching = q != null && !q.isBlank();
        int window = searching ? 1000 : limit;
        var rows = lists.listForUser(viewer, null, time, before, true, window);
        var built = summaries.summaries(viewer, rows, peers(viewer, rows));
        var items = new ArrayList<Map<String, Object>>();
        int consumed = 0;
        while (consumed < built.size() && items.size() < limit) {
            if (matchesName(built.get(consumed), q)) {
                items.add(built.get(consumed));
            }
            consumed++;
        }
        String next = null;
        if (consumed > 0 && (consumed < rows.size() || rows.size() == window)) {
            var last = rows.get(consumed - 1);
            next = Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString((viewer + ":" + activity(last).toEpochMilli() + ":" + last.get("id"))
                            .getBytes(StandardCharsets.UTF_8));
        }
        return map("items", items, "nextCursor", next);
    }

    private static Instant activity(Map<String, Object> row) {
        Object value = row.get("updatedAt");
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof java.time.LocalDateTime local) {
            return local.toInstant(java.time.ZoneOffset.UTC);
        }
        return (Instant) value;
    }

    /** Display profiles and the viewer's remarks for the direct conversations among the rows, sent together. */
    private Map<Long, Map<String, Object>> peers(long viewer, List<Map<String, Object>> rows) {
        var peerIds = new HashMap<Long, Long>();
        for (var row : rows) {
            if ("direct".equals(row.get("kind"))) {
                long first = ((Number) row.get("firstUserId")).longValue();
                long second = ((Number) row.get("secondUserId")).longValue();
                peerIds.put(((Number) row.get("id")).longValue(), first == viewer ? second : first);
            }
        }
        if (peerIds.isEmpty()) {
            return Map.of();
        }
        var others = new HashSet<>(peerIds.values());
        var calls = together(() -> accounts.remarksOf(viewer, others), () -> accounts.displayProfiles(others));
        var remarks = calls.first();
        var profiles = calls.second();
        var result = new HashMap<Long, Map<String, Object>>();
        peerIds.forEach((conversation, other) -> {
            var profile = profiles.get(other);
            if (profile != null) {
                result.put(conversation, peer(profile, remarks.containsKey(other), remarks.get(other)));
            }
        });
        return result;
    }

    /** A friend's remark is shown even when empty, as the friend list shows it. */
    private static Map<String, Object> peer(UserProfile profile, boolean friend, String remark) {
        var peer = map("id", profile.id(), "type", profile.type().value(), "nickname", profile.nickname());
        if (profile.status() != null && profile.status() != AccountStatus.ACTIVE) {
            peer.put("status", profile.status().value());
        }
        if (friend) {
            peer.put("remark", remark);
        }
        return peer;
    }

    record Both<A, B>(A first, B second) {}

    /** Two calls to the user service sent at the same time; the first runs on another thread. */
    private static <A, B> Both<A, B> together(Supplier<A> first, Supplier<B> second) {
        try (var reads = Executors.newVirtualThreadPerTaskExecutor()) {
            var asked = reads.submit(first::get);
            var answered = second.get();
            return new Both<>(asked.get(), answered);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while reading accounts", interrupted);
        } catch (ExecutionException failed) {
            throw failed.getCause() instanceof RuntimeException cause
                    ? cause
                    : new IllegalStateException(failed.getCause());
        }
    }

    /**
     * Several members' summaries of one conversation, as {@link #summaryFor} returns them, in a fixed number of
     * reads: one for the members' rows, then for a direct conversation the peers' display profiles and the members'
     * remarks side by side. A profile cache fill goes to {@code later}. See {@link ConversationSummaries#summariesOf}
     * for {@code known}.
     */
    public Map<Long, Map<String, Object>> summariesFor(
            long conversation,
            Collection<Long> members,
            MessageDO known,
            Set<Long> knownDeleters,
            Consumer<Runnable> later) {
        var rows = lists.listForMembers(conversation, members);
        var peerOf = new HashMap<Long, Long>();
        for (var row : rows) {
            if ("direct".equals(row.get("kind"))) {
                long viewer = ((Number) row.get("userId")).longValue();
                long first = ((Number) row.get("firstUserId")).longValue();
                long second = ((Number) row.get("secondUserId")).longValue();
                peerOf.put(viewer, first == viewer ? second : first);
            }
        }
        var peers = new HashMap<Long, Map<String, Object>>();
        if (!peerOf.isEmpty()) {
            var calls = together(
                    () -> accounts.remarks(peerOf),
                    () -> accounts.displayProfiles(new HashSet<>(peerOf.values()), later));
            var remarks = calls.first();
            var profiles = calls.second();
            peerOf.forEach((viewer, other) -> {
                var profile = profiles.get(other);
                if (profile != null) {
                    peers.put(viewer, peer(profile, remarks.containsKey(viewer), remarks.get(viewer)));
                }
            });
        }
        return summaries.summariesOf(rows, peers, known, knownDeleters);
    }

    public Map<String, Object> direct(ChatActor actor, long peer, String asAgent) {
        long viewer = accounts.perspective(actor, asAgent);
        ConversationDO direct = conversations.findDirect(Math.min(viewer, peer), Math.max(viewer, peer));
        if (direct == null) {
            throw fail("NOT_FOUND");
        }
        return detail(actor, direct.getId(), asAgent);
    }

    public Map<String, Object> detail(ChatActor actor, long conversation, String asAgent) {
        var result = summaryFor(accounts.perspective(actor, asAgent), conversation);
        if (result == null) {
            throw fail("NOT_FOUND");
        }
        return result;
    }

    /** The user's summary of one conversation, hidden or not, or null when they are not a member. */
    public Map<String, Object> summaryFor(long viewer, long conversation) {
        return summariesFor(viewer, List.of(conversation)).get(conversation);
    }

    /**
     * The user's summaries of these conversations, hidden or not, by conversation; one they are not a member of is
     * absent. The same reads however many conversations there are.
     */
    public Map<Long, Map<String, Object>> summariesFor(long viewer, Collection<Long> conversations) {
        if (conversations.isEmpty()) {
            return Map.of();
        }
        var rows = lists.listForUserIn(viewer, conversations);
        var result = new HashMap<Long, Map<String, Object>>();
        for (var summary : summaries.summaries(viewer, rows, peers(viewer, rows))) {
            result.put(Long.parseLong(summary.get("id").toString()), summary);
        }
        return result;
    }

    /** Unread messages that mention the viewer (or everyone, from a human), oldest first. */
    public Map<String, Object> mentions(ChatActor actor, long conversation, long after, int limit) {
        actor.human();
        limit(limit);
        if (after < 0) {
            throw fail("INVALID_ARGUMENT");
        }
        ConversationDO conv = conversations.selectById(conversation);
        if (conv == null) {
            throw fail("NOT_FOUND");
        }
        var member = db.member(conversation, actor.id());
        long start = Math.max(Math.max(member.getVisibleFromSeq(), conv.getExpiredBeforeSeq()), after + 1);
        // Bounded by the conversation's (conversation_id, seq) key: only the unread range is read.
        var rows = messages.listMentions(
                conversation, start, actor.id(), Long.toString(actor.id()), db.messageCutoff(), limit + 1);
        boolean more = rows.size() > limit;
        var items = rows.subList(0, Math.min(limit, rows.size())).stream()
                .map(row -> map("messageId", Long.toString(row.getId()), "seq", Long.toString(row.getSeq())))
                .toList();
        return map("items", items, "hasMore", more);
    }

    /**
     * Advances the reader's position, never backwards, with one statement outside a transaction, then reads the
     * position and the unread count after it with another (09 section 6.5). Their other tabs are told after the
     * reply. Returns the position and the count.
     */
    public Read read(ChatActor actor, long conversation, long seq) {
        actor.human();
        if (seq < 0) {
            throw fail("INVALID_ARGUMENT");
        }
        boolean advanced = members.raiseRead(conversation, actor.id(), seq) > 0;
        var state = lists
                .listUnread(List.of(actor.id()), List.of(conversation), db.messageCutoff(), ProtocolLimits.MAX_UNREAD)
                .stream()
                .findFirst()
                .orElseThrow(() -> fail("NOT_FOUND"));
        var read = new Read(((Number) state.get("readSeq")).longValue(), ((Number) state.get("unread")).intValue());
        if (advanced) {
            afterReply.execute(() -> notifications
                    .getObject()
                    .self(
                            actor.id(),
                            "read",
                            conversation,
                            map("readSeq", Long.toString(read.readSeq()), "unread", read.unread())));
        }
        return read;
    }

    /** A reader's position and the unread count after it. */
    public record Read(long readSeq, int unread) {}

    public void hide(ChatActor actor, long conversation) {
        actor.human();
        db.member(conversation, actor.id());
        var conv = conversations.selectById(conversation);
        if (conv.getKind() == ConversationKind.SYSTEM) {
            throw fail("FORBIDDEN");
        }
        members.hide(conversation, actor.id(), conv.getLastSeq());
        notifications
                .getObject()
                .self(actor.id(), "hidden", conversation, map("hiddenAtSeq", Long.toString(conv.getLastSeq())));
    }

    /** One statement decides and reads; see {@link TurnThinkingMapper#selectReadable}. */
    public Map<String, Object> thinking(ChatActor actor, long conversation, long turn, String asAgent) {
        actor.human();
        long viewer = accounts.perspective(actor, asAgent);
        var row = thinking.selectReadable(
                conversation,
                turn,
                viewer,
                Instant.now().minusSeconds(db.thinkingRetentionDays() * 86400L),
                db.messageCutoff());
        if (row == null) {
            throw fail("NOT_FOUND");
        }
        return map(
                "text",
                row.getText(),
                "truncated",
                row.isTruncated(),
                "originalBytes",
                row.getOriginalBytes(),
                "model",
                row.getModel());
    }

    private static boolean matchesName(Map<String, Object> summary, String q) {
        if (q == null || q.isBlank()) {
            return true;
        }
        String term = q.toLowerCase(Locale.ROOT);
        if (summary.get("peer") instanceof Map<?, ?> peer) {
            return Objects.toString(peer.get("nickname"), "")
                            .toLowerCase(Locale.ROOT)
                            .contains(term)
                    || Objects.toString(peer.get("remark"), "")
                            .toLowerCase(Locale.ROOT)
                            .contains(term);
        }
        return Objects.toString(summary.get("name"), "")
                .toLowerCase(Locale.ROOT)
                .contains(term);
    }

    @Override
    public void close() {
        followUps.close();
    }
}
