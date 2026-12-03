package com.duofolk.user.friend;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.Page;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.web.CursorPageRequest;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.api.UserProfile;
import com.duofolk.user.auth.AuthRateLimits;
import com.duofolk.user.friend.dto.FriendRequestView;
import com.duofolk.user.friend.dto.FriendView;
import com.duofolk.user.friend.entity.FriendRequestDO;
import com.duofolk.user.friend.mapper.FriendMapper;
import com.duofolk.user.friend.mapper.FriendRequestMapper;
import com.duofolk.user.friend.model.FriendRequestStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.function.ToLongFunction;

import static com.duofolk.user.account.AccountAccess.fail;

@Service
public class FriendService {
    private final FriendMapper friends;
    private final FriendRequestMapper requests;
    private final FriendTransactions transactions;
    private final UserDirectory profiles;
    private final AuthRateLimits rates;

    public FriendService(
            FriendMapper friends,
            FriendRequestMapper requests,
            FriendTransactions transactions,
            UserDirectory profiles,
            AuthRateLimits rates) {
        this.friends = friends;
        this.requests = requests;
        this.transactions = transactions;
        this.profiles = profiles;
        this.rates = rates;
    }

    public FriendRequestView request(long actor, long target, String message, String remark) {
        if (actor == target) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Cannot befriend yourself");
        }
        String note = AccountAccess.text(message, 100);
        String label = AccountAccess.text(remark, 32);
        rates.check("friend-request", Long.toString(actor), 60);
        return transactions.request(actor, target, note, label);
    }

    /** {@code remark} is the recipient's remark for the new contact and only applies to accept. */
    public void decide(long actor, long requestId, String action, String remark) {
        if (!Set.of("accept", "reject", "withdraw").contains(action)) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid friend request action");
        }
        String label = AccountAccess.text(remark, 32);
        // Read here so the transaction's first statement is the locking read of both users.
        var request = find(requestId);
        transactions.decide(
                actor, requestId, action, label, Long.parseLong(request.fromId()), Long.parseLong(request.toId()));
    }

    public FriendRequestView get(long actor, long id) {
        var request = find(id);
        if (!request.fromId().equals(Long.toString(actor)) && !request.toId().equals(Long.toString(actor))) {
            throw fail(ProtocolError.NOT_FOUND, "Request not found");
        }
        return withPeers(actor, List.of(request)).getFirst();
    }

    public Page<FriendRequestView> requests(long actor, String box, String status, String cursor, Integer limit) {
        if (!Set.of("incoming", "outgoing", "all").contains(box)
                || !Set.of("pending", "accepted", "rejected", "withdrawn", "expired", "all")
                        .contains(status)) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid request filter");
        }
        var page = CursorPageRequest.of(cursor, limit);
        String scope = actor + ":" + box + ":" + status;
        long before = cursor(scope, page.cursor(), Long.MAX_VALUE);
        var values = requests.list(actor, box, status, before, page.limit() + 1).stream()
                .map(FriendService::view)
                .toList();
        return page(withPeers(actor, values), page.limit(), scope, v -> Long.parseLong(v.id()));
    }

    /** Each request with the other user's profile, read for all of them with one batch read of the profile cache. */
    private List<FriendRequestView> withPeers(long actor, List<FriendRequestView> values) {
        String self = Long.toString(actor);
        var byId = new HashMap<String, UserProfile>();
        profiles.batch(values.stream().map(v -> peer(self, v)).distinct().toList())
                .forEach(p -> byId.put(p.id(), p));
        return values.stream().map(v -> v.withPeer(byId.get(peer(self, v)))).toList();
    }

    private static String peer(String self, FriendRequestView request) {
        return request.fromId().equals(self) ? request.toId() : request.fromId();
    }

    public Page<FriendView> friends(long actor, String cursor, Integer limit) {
        var page = CursorPageRequest.of(cursor, limit);
        String scope = actor + ":friends";
        long after = cursor(scope, page.cursor(), 0);
        var rows = friends.listPeers(actor, after, page.limit() + 1);
        var byId = new HashMap<String, UserProfile>();
        profiles.batch(rows.stream().map(r -> Long.toString(r.getFriendId())).toList())
                .forEach(p -> byId.put(p.id(), p));
        var values = rows.stream()
                .map(r -> new FriendView(byId.get(Long.toString(r.getFriendId())), r.getRemark()))
                .toList();
        return page(values, page.limit(), scope, v -> Long.parseLong(v.user().id()));
    }

    public void remark(long actor, long friend, String remark) {
        transactions.remark(actor, friend, AccountAccess.text(remark, 32));
    }

    public void remove(long actor, long friend) {
        transactions.remove(actor, friend);
    }

    private FriendRequestView find(long id) {
        var row = requests.findById(id);
        if (row == null) {
            throw fail(ProtocolError.NOT_FOUND, "Request not found");
        }
        return view(row);
    }

    static FriendRequestView view(FriendRequestDO row) {
        Instant created = row.getCreatedAt();
        var status = row.getStatus();
        if (status == FriendRequestStatus.PENDING
                && !created.plusSeconds(30L * 86400).isAfter(Instant.now())) {
            status = FriendRequestStatus.EXPIRED;
        }
        return new FriendRequestView(
                Long.toString(row.getId()),
                Long.toString(row.getFromId()),
                Long.toString(row.getToId()),
                row.getMessage(),
                status.value(),
                created);
    }

    private static long cursor(String scope, String cursor, long fallback) {
        if (cursor == null) {
            return fallback;
        }
        String value = CursorPageRequest.decode(cursor);
        String prefix = scope + ":";
        if (!value.startsWith(prefix)) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Cursor belongs to another list");
        }
        return UserDirectory.id(value.substring(prefix.length()));
    }

    private static <T> Page<T> page(List<T> values, int limit, String scope, ToLongFunction<T> id) {
        boolean more = values.size() > limit;
        var items = List.copyOf(values.subList(0, Math.min(limit, values.size())));
        return new Page<>(items, more ? CursorPageRequest.encode(scope + ":" + id.applyAsLong(items.getLast())) : null);
    }

    public void clean() {
        requests.expireStale();
        requests.deleteStale();
    }
}
