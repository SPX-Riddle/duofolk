package com.duofolk.user.friend;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.Page;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.friend.dto.FriendRequestCreate;
import com.duofolk.user.friend.dto.FriendRequestView;
import com.duofolk.user.friend.dto.FriendView;
import com.duofolk.user.friend.dto.RemarkRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1")
public class FriendController {
    private final FriendService friends;
    private final AccountAccess access;

    public FriendController(FriendService friends, AccountAccess access) {
        this.friends = friends;
        this.access = access;
    }

    @PostMapping("/friend-requests")
    public ApiResponse<FriendRequestView> create(
            CurrentIdentity identity, @Valid @RequestBody FriendRequestCreate body) {
        return ok(friends.request(
                access.actor(identity, null), UserDirectory.id(body.targetId()), body.message(), body.remark()));
    }

    @GetMapping({"/friend-requests", "/agents/{agentId}/friend-requests"})
    public ApiResponse<Page<FriendRequestView>> requests(
            CurrentIdentity identity,
            @PathVariable(required = false) String agentId,
            @RequestParam(defaultValue = "incoming") String box,
            @RequestParam(defaultValue = "pending") String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit) {
        return ok(friends.requests(access.actor(identity, agentId), box, status, cursor, limit));
    }

    @GetMapping({"/friend-requests/{id}", "/agents/{agentId}/friend-requests/{id}"})
    public ApiResponse<FriendRequestView> request(
            CurrentIdentity identity, @PathVariable(required = false) String agentId, @PathVariable String id) {
        return ok(friends.get(access.actor(identity, agentId), UserDirectory.id(id)));
    }

    @PostMapping({
        "/friend-requests/{id}/{action:accept|reject}",
        "/agents/{agentId}/friend-requests/{id}/{action:accept|reject}"
    })
    public ApiResponse<Void> decide(
            CurrentIdentity identity,
            @PathVariable(required = false) String agentId,
            @PathVariable String id,
            @PathVariable String action,
            @RequestBody(required = false) RemarkRequest body) {
        friends.decide(
                access.actor(identity, agentId), UserDirectory.id(id), action, body == null ? null : body.remark());
        return ok(null);
    }

    @DeleteMapping("/friend-requests/{id}")
    public ApiResponse<Void> withdraw(CurrentIdentity identity, @PathVariable String id) {
        friends.decide(access.actor(identity, null), UserDirectory.id(id), "withdraw", null);
        return ok(null);
    }

    @GetMapping({"/friends", "/agents/{agentId}/friends"})
    public ApiResponse<Page<FriendView>> friends(
            CurrentIdentity identity,
            @PathVariable(required = false) String agentId,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit) {
        return ok(friends.friends(access.actor(identity, agentId), cursor, limit));
    }

    @PatchMapping({"/friends/{userId}", "/agents/{agentId}/friends/{userId}"})
    public ApiResponse<Void> remark(
            CurrentIdentity identity,
            @PathVariable(required = false) String agentId,
            @PathVariable String userId,
            @Valid @RequestBody RemarkRequest body) {
        friends.remark(access.actor(identity, agentId), UserDirectory.id(userId), body.remark());
        return ok(null);
    }

    @DeleteMapping({"/friends/{userId}", "/agents/{agentId}/friends/{userId}"})
    public ApiResponse<Void> remove(
            CurrentIdentity identity, @PathVariable(required = false) String agentId, @PathVariable String userId) {
        friends.remove(access.actor(identity, agentId), UserDirectory.id(userId));
        return ok(null);
    }
}
