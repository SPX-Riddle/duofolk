package com.duofolk.chat.conversation;

import com.duofolk.chat.conversation.entity.ConversationDO;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.mapper.ConversationMapper;
import com.duofolk.chat.conversation.mapper.ConversationMemberMapper;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.messaging.ChatAccounts;
import com.duofolk.chat.messaging.ConversationNotifications;
import com.duofolk.chat.messaging.MessageFanout;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.common.data.IdGenerator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Direct and system conversations, found by their unique key {@code (kind, first_user_id, second_user_id)} or
 * created by the transaction that writes their first notice (09 section 5.5).
 *
 * <p>Each write has two halves. {@code prepare} runs before the transaction and reads what it needs in a fixed
 * number of calls: the existing conversations in one query, the members of new ones from the account service in
 * one batch, and the sequence numbers of existing ones in one Valkey round trip. {@code write} runs inside the
 * caller's transaction and only touches the database. A new conversation numbers its messages from 1 and never
 * takes numbers from {@link ConversationSequences}: its counter does not exist before the row commits, and the
 * first number taken later starts above the {@code last_seq} written here.
 */
@Service
public class ConversationCreation {
    /** A system notice to one user. */
    public record Notice(long userId, String type, Map<String, String> params, Instant occurredAt) {}

    /**
     * A friendship event of a normalized pair ({@code firstUserId < secondUserId}) with the pair's relationship
     * versions; {@code removerId} names who ended it and is null for an addition.
     */
    public record Friendship(
            long firstUserId,
            long secondUserId,
            long firstVersion,
            long secondVersion,
            boolean added,
            Long removerId,
            Instant occurredAt) {}

    /** What a prepare step read; {@code reserved} are the existing conversations it took numbers in. */
    public interface Prepared {
        Collection<Long> reserved();
    }

    /** Notices with their users' system conversations, the members of new ones and the first numbers taken. */
    public record PreparedNotices(
            List<Notice> notices,
            Map<Long, ConversationDO> existing,
            Map<Long, UserProfile> profiles,
            Map<Long, Long> first)
            implements Prepared {
        public Collection<Long> reserved() {
            return first.keySet();
        }
    }

    /** The pair's conversation if it exists, the members' profiles if it does not, and the number taken. */
    public record PreparedFriendship(
            Friendship friendship, ConversationDO existing, Map<Long, UserProfile> profiles, Long seq)
            implements Prepared {
        public Collection<Long> reserved() {
            return existing != null && seq != null ? List.of(existing.getId()) : List.of();
        }
    }

    private final ConversationMapper conversations;
    private final ConversationMemberMapper members;
    private final MessageMapper messages;
    private final ConversationSequences sequences;
    private final IdGenerator ids;
    private final JsonMapper json;
    private final ObjectProvider<ConversationNotifications> notifications;
    private final ObjectProvider<MessageFanout> fanout;
    private final ChatAccounts accounts;

    public ConversationCreation(
            ConversationMapper conversations,
            ConversationMemberMapper members,
            MessageMapper messages,
            ConversationSequences sequences,
            IdGenerator ids,
            JsonMapper json,
            ObjectProvider<ConversationNotifications> notifications,
            ObjectProvider<MessageFanout> fanout,
            ChatAccounts accounts) {
        this.conversations = conversations;
        this.members = members;
        this.messages = messages;
        this.sequences = sequences;
        this.ids = ids;
        this.json = json;
        this.notifications = notifications;
        this.fanout = fanout;
        this.accounts = accounts;
    }

    /**
     * Prepares and commits once more when the first commit collided: with a conversation another event created
     * meanwhile, or with a number the counter handed out again after Valkey lost writes (09 section 6.3).
     */
    public <P extends Prepared> void commit(Supplier<P> prepare, Consumer<P> transaction) {
        var prepared = prepare.get();
        try {
            transaction.accept(prepared);
        } catch (DuplicateKeyException collision) {
            String message = String.valueOf(collision.getMessage());
            if (message.contains("uq_message_sequence")) {
                prepared.reserved().forEach(sequences::recover);
            } else if (!message.contains("uq_conversation_pair")) {
                throw collision;
            }
            transaction.accept(prepare.get());
        }
    }

    public PreparedNotices prepare(List<Notice> notices) {
        if (notices.isEmpty()) {
            return new PreparedNotices(List.of(), Map.of(), Map.of(), Map.of());
        }
        var users = new LinkedHashSet<Long>();
        notices.forEach(notice -> users.add(notice.userId()));
        var existing = new HashMap<Long, ConversationDO>();
        conversations.listSystem(users).forEach(c -> existing.put(c.getFirstUserId(), c));
        var counts = new LinkedHashMap<Long, Integer>();
        var missing = new ArrayList<Long>();
        for (long user : users) {
            var conversation = existing.get(user);
            if (conversation == null) {
                missing.add(user);
            } else {
                counts.put(conversation.getId(), (int)
                        notices.stream().filter(n -> n.userId() == user).count());
            }
        }
        var profiles = missing.isEmpty() ? Map.<Long, UserProfile>of() : profiles(missing);
        var first = counts.isEmpty() ? Map.<Long, Long>of() : sequences.reserveEach(counts);
        return new PreparedNotices(notices, existing, profiles, first);
    }

    /**
     * Writes the notices in the caller's transaction: at most one statement each for new conversations, their
     * members, the existing conversations' numbers and the messages.
     */
    public void write(PreparedNotices prepared) {
        if (prepared.notices().isEmpty()) {
            return;
        }
        var conversationOf = new HashMap<Long, Long>();
        var next = new HashMap<Long, Long>(prepared.first());
        var created = new ArrayList<ConversationDO>();
        var newMembers = new ArrayList<ConversationMemberDO>();
        prepared.existing().forEach((user, c) -> conversationOf.put(user, c.getId()));
        var rows = new ArrayList<MessageDO>();
        var raised = new HashMap<Long, Long>();
        for (var notice : prepared.notices()) {
            Long conversation = conversationOf.get(notice.userId());
            if (conversation == null) {
                var row = conversation(ConversationKind.SYSTEM, notice.userId(), 0);
                created.add(row);
                newMembers.add(member(row.getId(), prepared.profiles(), notice.userId()));
                conversation = row.getId();
                conversationOf.put(notice.userId(), conversation);
                next.put(conversation, 1L);
            }
            long seq = next.merge(conversation, 1L, Long::sum) - 1;
            rows.add(message(conversation, seq, notice.type(), notice.params(), notice.occurredAt()));
            if (prepared.first().containsKey(conversation)) {
                raised.merge(conversation, seq, Math::max);
            }
        }
        for (var row : created) {
            row.setLastSeq(next.get(row.getId()) - 1);
        }
        if (!created.isEmpty()) {
            conversations.insertNew(created);
            members.insertRows(newMembers);
        }
        if (!raised.isEmpty()) {
            conversations.raiseLastSeq(raised);
        }
        messages.insertSystemMessages(rows);
        rows.forEach(row -> fanout.getObject().changed(row.getConversationId(), row.getId()));
    }

    public PreparedFriendship prepare(Friendship friendship) {
        var existing = conversations.findDirect(friendship.firstUserId(), friendship.secondUserId());
        if (existing == null) {
            return new PreparedFriendship(
                    friendship, null, profiles(List.of(friendship.firstUserId(), friendship.secondUserId())), null);
        }
        // A removal needs a number only as the boundary of the remover's new view, and only when it is newer.
        boolean boundary = !friendship.added() && newer(existing, friendship);
        Long seq = friendship.added() || boundary ? sequences.next(existing.getId()) : null;
        return new PreparedFriendship(friendship, existing, Map.of(), seq);
    }

    /** Applies the friendship to its conversation in the caller's transaction. */
    public void write(PreparedFriendship prepared) {
        var friendship = prepared.friendship();
        long conversation;
        Long message = null;
        if (prepared.existing() == null) {
            var row = conversation(ConversationKind.DIRECT, friendship.firstUserId(), friendship.secondUserId());
            row.setRelationshipActive(friendship.added());
            row.setFirstRelationVersion(friendship.firstVersion());
            row.setSecondRelationVersion(friendship.secondVersion());
            row.setLastSeq(friendship.added() ? 1 : 0);
            conversations.insertNew(List.of(row));
            members.insertRows(List.of(
                    member(row.getId(), prepared.profiles(), friendship.firstUserId()),
                    member(row.getId(), prepared.profiles(), friendship.secondUserId())));
            conversation = row.getId();
            if (friendship.added()) {
                message = insertFriendAdded(conversation, 1, friendship.occurredAt());
            }
        } else {
            conversation = prepared.existing().getId();
            var current = conversations.lockById(conversation);
            boolean newer = relationshipChanges(current, friendship);
            Long seq = friendship.added() ? prepared.seq() : null;
            if (newer || seq != null) {
                conversations.applyCreation(
                        conversation,
                        newer ? friendship.added() : null,
                        friendship.firstVersion(),
                        friendship.secondVersion(),
                        seq);
            }
            if (newer && friendship.removerId() != null) {
                long last = prepared.seq() != null ? prepared.seq() : current.getLastSeq();
                // The remover no longer sees the old history and the conversation leaves their list; the other
                // member keeps both. Re-adding starts the remover's view at the new friendship notice.
                members.clearView(conversation, friendship.removerId(), last + 1, last, last);
            }
            if (seq != null) {
                message = insertFriendAdded(conversation, seq, friendship.occurredAt());
            }
        }
        if (message != null) {
            fanout.getObject().changed(conversation, message);
        } else {
            // No message announces it, so both members learn of the new or changed conversation directly.
            notifications
                    .getObject()
                    .changed(conversation, List.of(friendship.firstUserId(), friendship.secondUserId()));
        }
    }

    private long insertFriendAdded(long conversation, long seq, Instant occurredAt) {
        var row = message(conversation, seq, "friendAdded", Map.of(), occurredAt);
        messages.insertSystemMessages(List.of(row));
        return row.getId();
    }

    private static boolean newer(ConversationDO current, Friendship friendship) {
        return friendship.firstVersion() > current.getFirstRelationVersion()
                && friendship.secondVersion() > current.getSecondRelationVersion();
    }

    /**
     * Whether the event's versions are newer than the conversation's. The versions are global per user, so a pair
     * moves both forward together; an event that is newer for one user and older for the other is inconsistent.
     */
    private static boolean relationshipChanges(ConversationDO current, Friendship friendship) {
        long first = current.getFirstRelationVersion();
        long second = current.getSecondRelationVersion();
        boolean newer = newer(current, friendship);
        boolean older = friendship.firstVersion() < first && friendship.secondVersion() < second;
        boolean same = friendship.firstVersion() == first && friendship.secondVersion() == second;
        if ((!newer && !older && !same) || same && current.isRelationshipActive() != friendship.added()) {
            throw new IllegalArgumentException("Inconsistent relationship versions");
        }
        return newer;
    }

    /** Member types decide who gets a change stream and who gets turns, so every member needs an account. */
    private Map<Long, UserProfile> profiles(List<Long> users) {
        var profiles = accounts.profiles(users);
        for (long user : users) {
            if (!profiles.containsKey(user)) {
                throw new IllegalStateException("No account for conversation member " + user);
            }
        }
        return profiles;
    }

    private ConversationDO conversation(ConversationKind kind, long first, long second) {
        var row = new ConversationDO();
        row.setId(ids.nextId());
        row.setKind(kind);
        row.setFirstUserId(first);
        row.setSecondUserId(second);
        return row;
    }

    private ConversationMemberDO member(long conversation, Map<Long, UserProfile> profiles, long user) {
        var profile = profiles.get(user);
        var member = new ConversationMemberDO();
        member.setConversationId(conversation);
        member.setUserId(user);
        member.setMembershipId(ids.nextId());
        member.setUserType(profile.type());
        member.setOwnerId(
                profile.owner() == null ? null : Long.valueOf(profile.owner().id()));
        return member;
    }

    private MessageDO message(long conversation, long seq, String type, Map<String, String> params, Instant at) {
        var row = new MessageDO();
        row.setConversationId(conversation);
        row.setId(ids.nextId());
        row.setSeq(seq);
        row.setContent(json.writeValueAsString(Map.of("type", type, "params", params)));
        row.setSentAt(at);
        return row;
    }
}
