package com.duofolk.chat.messaging;

import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.mapper.ConversationMemberMapper;
import com.duofolk.chat.conversation.model.MemberRole;
import com.duofolk.chat.messaging.mapper.ChatLifecycleGateMapper;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.model.AccountStatus;
import com.duofolk.chat.user.model.UserType;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;

/** Group invitees, membership rows and member lists. */
@Service
public class GroupRoster {
    private final ConversationStore db;
    private final ChatAccounts accounts;
    private final ConversationMemberMapper members;
    private final ChatLifecycleGateMapper gates;

    public GroupRoster(
            ConversationStore db,
            ChatAccounts accounts,
            ConversationMemberMapper members,
            ChatLifecycleGateMapper gates) {
        this.db = db;
        this.accounts = accounts;
        this.members = members;
        this.gates = gates;
    }

    /**
     * The invitees' profiles, in request order, after checking that each is a friend of the actor, active, and,
     * for an Agent, the actor's own. The friendships and the profiles are read in one batch request each, side by
     * side; {@code withActor} adds the actor's own profile, last, to the same profile request.
     */
    public LinkedHashMap<Long, UserProfile> invitees(ChatActor actor, List<String> ids, boolean withActor) {
        if (ids == null || ids.isEmpty() || ids.size() > 499 || new HashSet<>(ids).size() != ids.size()) {
            throw fail("INVALID_ARGUMENT");
        }
        var users = new ArrayList<Long>();
        for (String value : ids) {
            long user = id(value);
            if (user == actor.id()) {
                throw fail("NOT_FRIENDS");
            }
            users.add(user);
        }
        var asked = new ArrayList<>(users);
        if (withActor) {
            asked.add(actor.id());
        }
        Set<Long> friends;
        Map<Long, UserProfile> profiles;
        try (var reads = Executors.newVirtualThreadPerTaskExecutor()) {
            var friendships = reads.submit(() -> accounts.friendsAmong(actor.id(), users));
            profiles = accounts.profiles(asked);
            friends = friendships.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while reading friendships", interrupted);
        } catch (ExecutionException failed) {
            throw failed.getCause() instanceof RuntimeException cause
                    ? cause
                    : new IllegalStateException(failed.getCause());
        }
        var result = new LinkedHashMap<Long, UserProfile>();
        for (long user : asked) {
            if (user != actor.id() && !friends.contains(user)) {
                throw fail("NOT_FRIENDS");
            }
            var profile = profiles.get(user);
            if (profile == null) {
                throw fail("NOT_FOUND");
            }
            if (profile.status() == AccountStatus.BANNED) {
                throw fail("ACCOUNT_BANNED");
            }
            if (profile.status() != AccountStatus.ACTIVE) {
                throw fail("USER_DEACTIVATED");
            }
            if (user != actor.id()
                    && profile.type() == UserType.AGENT
                    && (profile.owner() == null || !profile.owner().id().equals(Long.toString(actor.id())))) {
                throw fail("NOT_AGENT_OWNER");
            }
            result.put(user, profile);
        }
        return result;
    }

    /** A new member row; it sees the conversation from {@code visible} on. */
    ConversationMemberDO member(long conversation, long user, MemberRole role, long visible, UserProfile profile) {
        var member = new ConversationMemberDO();
        member.setConversationId(conversation);
        member.setUserId(user);
        member.setMembershipId(db.ids.nextId());
        member.setRole(role);
        member.setVisibleFromSeq(visible);
        member.setReadSeq(visible - 1);
        member.setUserType(profile.type());
        member.setOwnerId(profile.owner() == null ? null : id(profile.owner().id()));
        return member;
    }

    /**
     * Inserts these member rows in the caller's transaction, or fails it when chat has seen one of the accounts
     * deactivated or banned. The insert holds the accounts' gates until the commit (see insertAdmitted).
     */
    void admit(long conversation, List<ConversationMemberDO> rows) {
        if (members.insertAdmitted(conversation, rows) == rows.size()) {
            return;
        }
        boolean banned = gates
                .listStatuses(rows.stream().map(ConversationMemberDO::getUserId).toList())
                .stream()
                .anyMatch(gate -> gate.getStatus() == AccountStatus.BANNED);
        throw fail(banned ? "ACCOUNT_BANNED" : "USER_DEACTIVATED");
    }

    /** A read: one query for the members and one batch of their profiles, without a lock or a transaction. */
    public Map<String, Object> members(ChatActor actor, long conversation, String asAgent) {
        long viewer = accounts.perspective(actor, asAgent);
        var rows = members.listMembers(conversation);
        if (rows.stream().noneMatch(m -> m.getUserId() == viewer)) {
            throw fail("NOT_FOUND");
        }
        var profiles = accounts.displayProfiles(
                rows.stream().map(ConversationMemberDO::getUserId).toList());
        return map(
                "items",
                rows.stream()
                        .map(m -> map(
                                "user", profiles.get(m.getUserId()),
                                "role", m.getRole() == null ? null : m.getRole().value(),
                                "membershipId", Long.toString(m.getMembershipId()),
                                "visibleFromSeq", Long.toString(m.getVisibleFromSeq())))
                        .toList());
    }

    public Map<Long, UserProfile> memberProfiles(long conversation) {
        return accounts.displayProfiles(members.listMemberIds(conversation));
    }
}
