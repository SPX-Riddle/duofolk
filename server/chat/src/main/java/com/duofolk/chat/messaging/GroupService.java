package com.duofolk.chat.messaging;

import com.duofolk.chat.ChatProperties;
import com.duofolk.chat.conversation.ConversationSequences;
import com.duofolk.chat.conversation.entity.ConversationDO;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.mapper.ConversationMapper;
import com.duofolk.chat.conversation.mapper.ConversationMemberMapper;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.conversation.model.MemberRole;
import com.duofolk.chat.messaging.dto.CreateGroupRequest;
import com.duofolk.chat.messaging.entity.ChatGroupDO;
import com.duofolk.chat.messaging.entity.LockedGroupDO;
import com.duofolk.chat.messaging.mapper.ChatGroupMapper;
import com.duofolk.chat.messaging.model.GroupStatus;
import com.duofolk.chat.user.UserProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.LongConsumer;

import static com.duofolk.chat.messaging.ChatValues.digest;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.preview;
import static com.duofolk.chat.messaging.ChatValues.requestId;
import static com.duofolk.chat.messaging.ChatValues.text;

/**
 * Group operations (09 section 5.3): the accounts are read in batches before the transaction and the sequence
 * numbers of the notices are taken before it too; one transaction then locks the conversation row first and makes
 * the change. Each message is delivered after the commit, and the members' changed summaries are sent off the
 * request path.
 */
@Service
public class GroupService {
    private static final Logger LOG = LoggerFactory.getLogger(GroupService.class);
    /** The notices a removal may write: the departure, and the dissolution when no person is left. */
    public static final int REMOVAL_NOTICES = 2;

    private final ConversationStore db;
    private final ChatAccounts accounts;
    private final TurnBridge turns;
    private final ConversationMapper conversations;
    private final ConversationMemberMapper members;
    private final ChatGroupMapper groups;
    private final GroupRoster roster;
    private final ConversationSequences sequences;
    /** Runs the summary updates of a committed change; they are best effort and not part of the response. */
    private final Executor later;

    private final int maximum;

    @Autowired
    public GroupService(
            ConversationStore db,
            ChatAccounts accounts,
            TurnBridge turns,
            ConversationMapper conversations,
            ConversationMemberMapper members,
            ChatGroupMapper groups,
            GroupRoster roster,
            ConversationSequences sequences,
            ChatProperties chat) {
        this(
                db,
                accounts,
                turns,
                conversations,
                members,
                groups,
                roster,
                sequences,
                chat,
                work -> Thread.ofVirtual().name("chat-group-summaries").start(work));
    }

    public GroupService(
            ConversationStore db,
            ChatAccounts accounts,
            TurnBridge turns,
            ConversationMapper conversations,
            ConversationMemberMapper members,
            ChatGroupMapper groups,
            GroupRoster roster,
            ConversationSequences sequences,
            ChatProperties chat,
            Executor later) {
        this.db = db;
        this.maximum = chat.maxGroupMembers();
        this.accounts = accounts;
        this.turns = turns;
        this.conversations = conversations;
        this.members = members;
        this.groups = groups;
        this.roster = roster;
        this.sequences = sequences;
        this.later = later;
    }

    /**
     * Creates the group, its members and its creation notice in one transaction. The group row carries the
     * request's idempotency key: the same request again returns the group it created.
     */
    public long create(ChatActor actor, CreateGroupRequest request) {
        actor.human();
        requestId(request.clientRequestId());
        var invitees = roster.invitees(actor, request.memberIds(), true);
        if (invitees.size() > maximum) {
            throw fail("GROUP_FULL");
        }
        String name = request.name() == null || request.name().isBlank()
                ? preview(
                        String.join(
                                ", ",
                                invitees.values().stream()
                                        .limit(3)
                                        .map(UserProfile::nickname)
                                        .toList()),
                        32)
                : text(request.name(), 1, 32);
        String requestDigest = digest(db.json.writeValueAsString(request));
        long conversation = db.ids.nextId();
        try {
            db.transactions().executeWithoutResult(status -> {
                var group = new ChatGroupDO();
                group.setConversationId(conversation);
                group.setName(name);
                group.setOwnerId(actor.id());
                group.setStatus(GroupStatus.ACTIVE);
                group.setCreatorId(actor.id());
                group.setClientRequestId(request.clientRequestId());
                group.setRequestDigest(requestDigest);
                groups.insertGroup(group);
                var row = new ConversationDO();
                row.setId(conversation);
                row.setKind(ConversationKind.GROUP);
                row.setLastSeq(1);
                conversations.insertNew(List.of(row));
                var rows = new ArrayList<ConversationMemberDO>();
                invitees.forEach((user, profile) -> rows.add(roster.member(
                        conversation, user, user == actor.id() ? MemberRole.OWNER : MemberRole.MEMBER, 1, profile)));
                roster.admit(conversation, rows);
                // Every member sees the group from this notice on, so its delivery carries their summaries.
                db.systemOfNew(
                        conversation,
                        List.of(new ConversationStore.Notice(
                                "groupCreated", Map.of("creatorId", Long.toString(actor.id())))));
            });
            return conversation;
        } catch (DuplicateKeyException repeated) {
            var existing = String.valueOf(repeated.getMessage()).contains("uq_group_request")
                    ? groups.findByRequest(actor.id(), request.clientRequestId())
                    : null;
            if (existing == null) {
                throw repeated;
            }
            if (!requestDigest.equals(existing.getRequestDigest())) {
                throw fail("IDEMPOTENCY_CONFLICT");
            }
            return existing.getConversationId();
        }
    }

    /** Adds the invitees who are not members yet, each with a join notice, in one transaction. */
    public void invite(ChatActor actor, long conversation, List<String> requested) {
        actor.human();
        var invitees = roster.invitees(actor, requested, false);
        var asked = new ArrayList<>(invitees.keySet());
        asked.add(actor.id());
        var added = new ArrayList<Long>();
        numbered(
                conversation,
                invitees.size(),
                first -> db.transactions().executeWithoutResult(status -> {
                    added.clear();
                    var group = writable(lock(conversation, asked), actor.id());
                    var present = group.members();
                    var rows = new ArrayList<ConversationMemberDO>();
                    var notices = new ArrayList<ConversationStore.Notice>();
                    invitees.forEach((user, profile) -> {
                        if (!present.contains(user)) {
                            rows.add(
                                    roster.member(conversation, user, MemberRole.MEMBER, first + rows.size(), profile));
                            notices.add(new ConversationStore.Notice(
                                    "memberJoined",
                                    Map.of("userId", user.toString(), "inviterId", Long.toString(actor.id()))));
                        }
                    });
                    if (rows.isEmpty()) {
                        return;
                    }
                    if (group.getMemberCount() + rows.size() > maximum) {
                        throw fail("GROUP_FULL");
                    }
                    roster.admit(conversation, rows);
                    db.system(conversation, first, notices);
                    rows.forEach(row -> added.add(row.getUserId()));
                }));
        if (!added.isEmpty()) {
            summariesChanged(conversation, List.of());
        }
    }

    public void leave(ChatActor actor, long conversation, String asAgent) {
        long user = accounts.perspective(actor, asAgent);
        remove(actor, conversation, user, false);
    }

    public void remove(ChatActor actor, long conversation, long user, boolean kicked) {
        if (kicked) {
            actor.human();
        }
        numbered(
                conversation,
                REMOVAL_NOTICES,
                first -> db.transactions().executeWithoutResult(status -> {
                    var group = group(lock(conversation, List.of(actor.id(), user)));
                    if (!group.members().contains(kicked ? actor.id() : user)) {
                        throw fail("NOT_FOUND");
                    }
                    if (kicked && (group.getOwnerId() != actor.id() || user == actor.id())) {
                        throw fail("FORBIDDEN");
                    }
                    removeInTransaction(
                            conversation,
                            user,
                            null,
                            kicked ? "memberRemoved" : "memberLeft",
                            kicked ? actor.id() : null,
                            first);
                }));
    }

    /**
     * Removes the member in the caller's transaction, which locked the conversation row; {@code firstSeq} starts
     * {@link #REMOVAL_NOTICES} numbers taken before it. The last person leaving dissolves the group, and an
     * owner leaving hands the group to the person who has been a member longest. {@code operator} is the owner who
     * removed the member, null when the member left or their account did.
     */
    public void removeInTransaction(
            long conversation, long user, Long expectedMembership, String reason, Long operator, long firstSeq) {
        ConversationMemberDO member = members.selectMember(conversation, user);
        if (member == null || expectedMembership != null && member.getMembershipId() != expectedMembership) {
            return;
        }
        turns.cancelMember(conversation, user, member.getMembershipId(), reason);
        members.deleteMember(conversation, user);
        var group = groups.selectById(conversation);
        var notices = new ArrayList<ConversationStore.Notice>();
        Long owner = members.firstHuman(conversation);
        if (owner == null) {
            if (group.getStatus() != GroupStatus.DISSOLVED) {
                turns.cancelConversation(conversation, "groupDissolved");
                groups.updateStatus(conversation, GroupStatus.DISSOLVED);
                notices.add(new ConversationStore.Notice("groupDissolved", Map.of()));
            }
        } else if (group.getOwnerId() == user) {
            groups.updateOwner(conversation, owner);
            members.setOwnerRole(conversation, owner);
        }
        notices.add(new ConversationStore.Notice(
                reason,
                operator == null
                        ? Map.of("userId", Long.toString(user))
                        : Map.of("userId", Long.toString(user), "operatorId", Long.toString(operator))));
        db.system(conversation, firstSeq, notices);
        // The member who left learns that the conversation left their list.
        summariesChanged(conversation, List.of(user));
    }

    public void dissolve(ChatActor actor, long conversation) {
        actor.human();
        numbered(
                conversation,
                1,
                seq -> db.transactions().executeWithoutResult(status -> {
                    var group = group(lock(conversation, List.of(actor.id())));
                    if (!group.members().contains(actor.id())) {
                        throw fail("NOT_FOUND");
                    }
                    if (group.getOwnerId() != actor.id()) {
                        throw fail("FORBIDDEN");
                    }
                    if (group.getStatus() == GroupStatus.DISSOLVED) {
                        return;
                    }
                    turns.cancelConversation(conversation, "groupDissolved");
                    groups.updateStatus(conversation, GroupStatus.DISSOLVED);
                    db.system(conversation, seq, "groupDissolved", Map.of());
                    summariesChanged(conversation, List.of());
                }));
    }

    public void rename(ChatActor actor, long conversation, String name) {
        actor.human();
        text(name, 1, 32);
        numbered(
                conversation,
                1,
                seq -> db.transactions().executeWithoutResult(status -> {
                    var group = writable(lock(conversation, List.of(actor.id())), actor.id());
                    if (group.getOwnerId() != actor.id()) {
                        throw fail("FORBIDDEN");
                    }
                    groups.updateName(conversation, name);
                    db.system(conversation, seq, "groupRenamed", Map.of("name", name));
                    summariesChanged(conversation, List.of());
                }));
    }

    public Map<String, Object> members(ChatActor actor, long conversation, String asAgent) {
        return roster.members(actor, conversation, asAgent);
    }

    public Map<Long, UserProfile> memberProfiles(long conversation) {
        return roster.memberProfiles(conversation);
    }

    /**
     * Takes {@code count} numbers before the transaction and runs it with the first. When the insert collides
     * with a number already used, because the counter lost writes, the counter is raised above the stored numbers
     * and the transaction runs once more with new ones (09 section 6.3).
     */
    private void numbered(long conversation, int count, LongConsumer transaction) {
        try {
            transaction.accept(sequences.reserve(conversation, count));
        } catch (DuplicateKeyException collision) {
            if (!String.valueOf(collision.getMessage()).contains("uq_message_sequence")) {
                throw collision;
            }
            sequences.recover(conversation);
            transaction.accept(sequences.reserve(conversation, count));
        }
    }

    /** The transaction's first statement: the locked conversation, its group and which of these users are in it. */
    private LockedGroupDO lock(long conversation, Collection<Long> users) {
        var locked = groups.lockGroup(conversation, users);
        if (locked == null) {
            throw fail("NOT_FOUND");
        }
        return locked;
    }

    private static LockedGroupDO group(LockedGroupDO locked) {
        if (locked.getStatus() == null) {
            throw fail("NOT_FOUND");
        }
        return locked;
    }

    /** A group the actor is a member of and may write to. */
    private static LockedGroupDO writable(LockedGroupDO locked, long actor) {
        if (!locked.members().contains(actor)) {
            throw fail("NOT_FOUND");
        }
        group(locked);
        if (locked.getKind() == ConversationKind.SYSTEM || locked.getStatus() != GroupStatus.ACTIVE) {
            throw fail("FORBIDDEN");
        }
        return locked;
    }

    /** After the commit, the people in the group (and {@code also}) receive its new summary, off the request. */
    private void summariesChanged(long conversation, List<Long> also) {
        ChatValues.afterCommit(() -> later.execute(() -> {
            try {
                var users = new LinkedHashSet<>(db.humans(conversation));
                users.addAll(also);
                db.changed(conversation, List.copyOf(users));
            } catch (RuntimeException failure) {
                LOG.warn("Members of conversation {} did not receive its new summary", conversation, failure);
            }
        }));
    }
}
