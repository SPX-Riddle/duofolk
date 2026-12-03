package com.duofolk.user.friend;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.data.IdGenerator;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.agent.mapper.AgentMapper;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.friend.dto.FriendRequestView;
import com.duofolk.user.friend.entity.FriendRequestDO;
import com.duofolk.user.friend.entity.RelationVersionRow;
import com.duofolk.user.friend.mapper.FriendMapper;
import com.duofolk.user.friend.mapper.FriendRequestMapper;
import com.duofolk.user.friend.model.FriendRequestStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.duofolk.user.account.AccountAccess.fail;

@Service
public class FriendTransactions {
    private static final int FRIEND_LIMIT = 2000;

    private final UserMapper users;
    private final FriendMapper friends;
    private final FriendRequestMapper requests;
    private final AgentMapper agents;
    private final AccountAccess access;
    private final UserEvents events;
    private final IdGenerator ids;
    private final FriendDirectory directory;

    public FriendTransactions(
            UserMapper users,
            FriendMapper friends,
            FriendRequestMapper requests,
            AgentMapper agents,
            AccountAccess access,
            UserEvents events,
            IdGenerator ids,
            FriendDirectory directory) {
        this.users = users;
        this.friends = friends;
        this.requests = requests;
        this.agents = agents;
        this.access = access;
        this.events = events;
        this.ids = ids;
        this.directory = directory;
    }

    /**
     * Locks both users, then reads everything the request depends on in one statement; the new request's view is
     * built from what was written instead of read back.
     */
    @Transactional
    public FriendRequestView request(long actor, long target, String note, String label) {
        var versions = access.lockActiveRelations(actor, target);
        String pair = pair(actor, target);
        var state = requests.pairState(actor, target, pair);
        boolean pending = state.getPendingId() != null;
        if (pending && state.isPendingExpired()) {
            requests.expirePair(pair);
            pending = false;
        }
        // After a one-way removal the remaining side may request again to restore the friendship.
        if (state.isFromHasTo() && state.isToHasFrom()) {
            throw fail(ProtocolError.ALREADY_FRIENDS, "Already friends");
        }
        if ((!state.isFromHasTo() && state.getFromFriends() >= FRIEND_LIMIT)
                || (!state.isToHasFrom() && state.getToFriends() >= FRIEND_LIMIT)) {
            throw fail(ProtocolError.FRIEND_LIMIT_REACHED, "Friend limit reached");
        }
        if (pending) {
            if (state.getPendingFromId() == actor) {
                throw fail(ProtocolError.FRIEND_REQUEST_PENDING, "A request is already pending");
            }
            var request = new FriendRequestDO();
            request.setId(state.getPendingId());
            request.setFromId(state.getPendingFromId());
            request.setToId(state.getPendingToId());
            request.setRemark(state.getPendingRemark());
            accept(request, label, versions);
            return new FriendRequestView(
                    Long.toString(request.getId()),
                    Long.toString(request.getFromId()),
                    Long.toString(request.getToId()),
                    state.getPendingMessage(),
                    FriendRequestStatus.ACCEPTED.value(),
                    state.getPendingCreatedAt());
        }
        if (state.isRejectedRecently()) {
            throw fail(ProtocolError.FRIEND_REQUEST_COOLDOWN, "Please wait before requesting again");
        }
        long id = ids.nextId();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var request = new FriendRequestDO();
        request.setId(id);
        request.setFromId(actor);
        request.setToId(target);
        request.setMessage(note);
        request.setRemark(label);
        request.setCreatedAt(now);
        requests.insertRequest(request);
        events.emit(
                "FriendRequestCreated",
                "friendRequest",
                id,
                1,
                Map.of(
                        "requestId",
                        Long.toString(id),
                        "fromId",
                        Long.toString(actor),
                        "toId",
                        Long.toString(target),
                        "message",
                        note));
        return new FriendRequestView(
                Long.toString(id),
                Long.toString(actor),
                Long.toString(target),
                note,
                FriendRequestStatus.PENDING.value(),
                now);
    }

    /**
     * The caller reads the request's two users before the transaction; a request never changes them.
     * The first statement below is a locking read, so a decision that waited for the winner sees what
     * the winner committed instead of an older snapshot.
     */
    @Transactional
    public void decide(long actor, long requestId, String action, String receiverRemark, long from, long to) {
        if (actor != (action.equals("withdraw") ? from : to)) {
            throw fail(ProtocolError.NOT_FOUND, "Request not found");
        }
        var versions = access.lockActiveRelations(from, to);
        // Reads the effective status, so an expired request needs no write before the check.
        var current = requests.lockForDecision(requestId);
        if (current == null || current.getFromId() != from || current.getToId() != to) {
            throw fail(ProtocolError.NOT_FOUND, "Request not found");
        }
        var outcome = switch (action) {
            case "accept" -> FriendRequestStatus.ACCEPTED;
            case "reject" -> FriendRequestStatus.REJECTED;
            default -> FriendRequestStatus.WITHDRAWN;
        };
        if (current.getStatus() == outcome) {
            return;
        }
        if (current.getStatus() != FriendRequestStatus.PENDING) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Request is no longer pending");
        }
        if (action.equals("accept")) {
            if ((!current.isFromHasTo() && current.getFromFriends() >= FRIEND_LIMIT)
                    || (!current.isToHasFrom() && current.getToFriends() >= FRIEND_LIMIT)) {
                throw fail(ProtocolError.FRIEND_LIMIT_REACHED, "Friend limit reached");
            }
            accept(current, receiverRemark, versions);
        } else {
            requests.updateStatus(requestId, outcome);
        }
    }

    @Transactional
    public void remark(long actor, long friend, String label) {
        // A remark lives only in the actor's directory, so only the actor's cache is fenced.
        var versions = access.lockActiveRelations(actor);
        if (friends.updateRemark(actor, friend, label) == 0 && !isFriend(actor, friend)) {
            throw fail(ProtocolError.NOT_FRIENDS, "Not friends");
        }
        users.incrementRelationVersion(List.of(actor));
        var version = versions.get(actor);
        directory.edgesChanged(List.of(
                new FriendDirectory.Edge(actor, friend, version.getStatusVersion(), version.getRelationVersion() + 1)));
    }

    @Transactional
    public void remove(long actor, long friend) {
        // A deactivated Agent's retained friend relationship may still be removed by its peer.
        var versions = new HashMap<Long, RelationVersionRow>();
        users.lockRelationVersions(List.of(actor, friend)).forEach(row -> versions.put(row.getId(), row));
        if (agents.countOwnerRelationship(actor, friend) > 0) {
            throw fail(ProtocolError.CANNOT_REMOVE_OWNER, "An owner and their Agent remain friends");
        }
        if (!isFriend(actor, friend)) {
            return;
        }
        // Removal is one-way: the other user keeps this contact, but messaging requires both rows.
        friends.deleteOne(actor, friend);
        users.incrementRelationVersion(List.of(actor, friend));
        fenceDirectory(versions, actor, friend);
        events.emit(List.of(relationChange("FriendRemoved", actor, friend, versions)));
    }

    /** Both users and the request are locked; {@code versions} are the users' relation versions before. */
    private void accept(FriendRequestDO request, String receiverRemark, Map<Long, RelationVersionRow> versions) {
        long from = request.getFromId();
        long to = request.getToId();
        String senderRemark = request.getRemark();
        // A side that never removed the other keeps its original row and private remark.
        friends.insertBoth(from, to, senderRemark, receiverRemark, false);
        requests.acceptRaisingRelationVersions(request.getId());
        fenceDirectory(versions, from, to);
        events.emit(List.of(
                new UserEvents.Change(
                        "FriendRequestAccepted",
                        "friendRequest",
                        request.getId(),
                        2,
                        Map.of(
                                "requestId",
                                Long.toString(request.getId()),
                                "fromId",
                                Long.toString(from),
                                "toId",
                                Long.toString(to))),
                relationChange("FriendAdded", from, to, versions)));
    }

    /** Fences each user's field for the other at the versions the change left behind, in one round trip. */
    private void fenceDirectory(Map<Long, RelationVersionRow> versions, long from, long to) {
        var a = versions.get(from);
        var b = versions.get(to);
        directory.edgesChanged(List.of(
                new FriendDirectory.Edge(from, to, a.getStatusVersion(), a.getRelationVersion() + 1),
                new FriendDirectory.Edge(to, from, b.getStatusVersion(), b.getRelationVersion() + 1)));
    }

    /** The event of a relation change after both versions were raised by one. */
    private static UserEvents.Change relationChange(
            String type, long from, long to, Map<Long, RelationVersionRow> before) {
        long a = before.get(from).getRelationVersion() + 1;
        long b = before.get(to).getRelationVersion() + 1;
        return new UserEvents.Change(
                type,
                "user",
                from,
                a,
                Map.of(
                        "userId",
                        Long.toString(from),
                        "friendId",
                        Long.toString(to),
                        "userVersion",
                        a,
                        "friendVersion",
                        b));
    }

    private boolean isFriend(long a, long b) {
        return friends.count(a, b) > 0;
    }

    static String pair(long a, long b) {
        return Math.min(a, b) + ":" + Math.max(a, b);
    }
}
