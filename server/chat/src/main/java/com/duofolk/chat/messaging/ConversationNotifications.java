package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.model.RowKey;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.duofolk.chat.messaging.ChatValues.afterCommit;

/**
 * Writes the change stream events that are not a message: they are committed state already, so each event is
 * appended after the commit and is best effort. A client that misses one reloads the affected view.
 */
@Service
public class ConversationNotifications {
    private final MessageFanout fanout;
    private final Inbox inbox;
    /** Lazy: summaries are rendered by the queries, which depend on this class. */
    private final ObjectProvider<ConversationQueries> queries;

    public ConversationNotifications(MessageFanout fanout, Inbox inbox, ObjectProvider<ConversationQueries> queries) {
        this.fanout = fanout;
        this.inbox = inbox;
        this.queries = queries;
    }

    /** A recall, reaction or other change of a message reaches everyone who can see it. */
    public void recalled(long conversation, long message) {
        fanout.changed(conversation, message);
    }

    /** Messages one recall changed, the recalled one and those that quote it, reach their receivers together. */
    public void recalledAll(long conversation, List<Long> messages) {
        fanout.changedAll(conversation, messages);
    }

    /** An event only this user sees, such as their read position, a hide or a deletion for themselves. */
    public void self(long user, String kind, long conversation, Map<String, Object> fields) {
        var stored = event(kind, conversation);
        stored.putAll(fields);
        afterCommit(() -> inbox.append(List.of(new Inbox.Event(user, stored, Map.of()))));
    }

    /**
     * Each user receives their current summary of the conversation, or null when they left it. The summaries are
     * read for all of them at once, so the reads do not grow with the members.
     */
    public void changed(long conversation, Collection<Long> users) {
        var targets = List.copyOf(users);
        afterCommit(() -> {
            var summaries = queries.getObject().summariesFor(conversation, targets, null, Set.of(), Runnable::run);
            var events = new ArrayList<Inbox.Event>();
            for (long user : targets) {
                events.add(new Inbox.Event(
                        user, event("conversationUpdated", conversation), conversationField(summaries.get(user))));
            }
            inbox.append(events);
        });
    }

    public void changed(long conversation, long user) {
        changed(conversation, List.of(user));
    }

    /** A turn state change for the person who sent its trigger message. */
    public void turn(long user, long conversation, Map<String, Object> state) {
        turns(conversation, Map.of(user, List.of(state)));
    }

    /** Turn states of one conversation for their viewers, appended together: one change stream round trip. */
    public void turns(long conversation, Map<Long, List<Map<String, Object>>> states) {
        var events = new ArrayList<Inbox.Event>();
        states.forEach((user, list) -> list.forEach(state -> {
            var stored = event("turnUpdated", conversation);
            stored.put("turnId", state.get("turnId"));
            events.add(new Inbox.Event(user, stored, Map.of("turn", state)));
        }));
        if (!events.isEmpty()) {
            afterCommit(() -> inbox.append(events));
        }
    }

    /**
     * The viewer's events after {@code after} with what they refer to as it is now. Events are never dropped,
     * so the numbers stay consecutive; one whose subject is gone carries only its references. The page stops
     * early so that the frame stays below {@code byteBudget}. What the events refer to is read for the whole page
     * at once: its messages and turn states together, then its conversations' summaries.
     */
    public Map<String, Object> sync(long viewer, long after, int limit, int byteBudget) {
        var page = inbox.read(viewer, after, limit);
        var messages = new LinkedHashSet<RowKey>();
        var turns = new LinkedHashSet<RowKey>();
        var conversations = new LinkedHashSet<Long>();
        for (var stored : page.events()) {
            switch (stored.get("kind").toString()) {
                case "messageCreated", "messageUpdated" -> messages.add(key(stored, "messageId"));
                case "conversationUpdated" -> conversations.add(conversation(stored));
                case "turnUpdated" -> turns.add(key(stored, "turnId"));
                default -> {}
            }
        }
        var reader = queries.getObject();
        var views = messages.isEmpty() && turns.isEmpty()
                ? new ConversationMessageRenderer.Views(Map.of(), Map.of())
                : reader.views(viewer, messages, turns);
        var summaries = reader.summariesFor(viewer, conversations);
        var events = new ArrayList<Map<String, Object>>();
        int bytes = 0;
        for (var stored : page.events()) {
            var event = new LinkedHashMap<>(stored);
            switch (stored.get("kind").toString()) {
                case "messageCreated", "messageUpdated" ->
                    putPresent(event, "message", views.messages().get(key(stored, "messageId")));
                // A summary is null for a conversation the viewer left, as before.
                case "conversationUpdated" -> event.put("conversation", summaries.get(conversation(stored)));
                case "turnUpdated" -> putPresent(event, "turn", views.turns().get(key(stored, "turnId")));
                default -> {}
            }
            bytes += inbox.size(event);
            if (bytes > byteBudget && !events.isEmpty()) {
                return map(page.inboxSeq(), events, true, false);
            }
            events.add(event);
        }
        return map(page.inboxSeq(), events, page.hasMore(), page.resetRequired());
    }

    private static long conversation(Map<String, Object> stored) {
        return ChatValues.id(stored.get("conversationId").toString());
    }

    private static RowKey key(Map<String, Object> stored, String field) {
        return new RowKey(conversation(stored), ChatValues.id(stored.get(field).toString()));
    }

    private static void putPresent(Map<String, Object> event, String field, Map<String, Object> value) {
        if (value != null) {
            event.put(field, value);
        }
    }

    private static Map<String, Object> map(
            long inboxSeq, List<Map<String, Object>> events, boolean hasMore, boolean resetRequired) {
        return ChatValues.map(
                "inboxSeq",
                Long.toString(inboxSeq),
                "events",
                events,
                "hasMore",
                hasMore,
                "resetRequired",
                resetRequired);
    }

    public long inboxSeq(long user) {
        return inbox.current(user);
    }

    private static Map<String, Object> conversationField(Map<String, Object> summary) {
        var value = new LinkedHashMap<String, Object>();
        value.put("conversation", summary);
        return value;
    }

    private static LinkedHashMap<String, Object> event(String kind, long conversation) {
        var value = new LinkedHashMap<String, Object>();
        value.put("kind", kind);
        value.put("conversationId", Long.toString(conversation));
        return value;
    }
}
