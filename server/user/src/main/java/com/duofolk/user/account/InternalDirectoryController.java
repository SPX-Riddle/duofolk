package com.duofolk.user.account;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.user.account.dto.AgentBatchRequest;
import com.duofolk.user.account.dto.FriendListsRequest;
import com.duofolk.user.account.dto.FriendRemarksRequest;
import com.duofolk.user.account.dto.ProfileBatchRequest;
import com.duofolk.user.agent.AgentDirectory;
import com.duofolk.user.api.AgentSummary;
import com.duofolk.user.api.FriendCheckRequest;
import com.duofolk.user.api.FriendCheckResponse;
import com.duofolk.user.api.FriendList;
import com.duofolk.user.api.FriendRemark;
import com.duofolk.user.api.UserProfile;
import com.duofolk.user.friend.FriendDirectory;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/internal/v1")
public class InternalDirectoryController {
    private final UserDirectory users;
    private final FriendDirectory friends;
    private final AgentDirectory agents;

    public InternalDirectoryController(UserDirectory users, FriendDirectory friends, AgentDirectory agents) {
        this.users = users;
        this.friends = friends;
        this.agents = agents;
    }

    @PostMapping("/profiles/batch")
    public ApiResponse<List<UserProfile>> profiles(@Valid @RequestBody ProfileBatchRequest request) {
        return ok(users.batch(request.ids()));
    }

    /** Every answer comes from the cached directories; the request order is kept. */
    @PostMapping("/friends/check")
    public ApiResponse<List<FriendCheckResponse>> friends(@Valid @RequestBody FriendCheckRequest request) {
        var pairs = request.pairs().stream()
                .map(pair ->
                        new FriendDirectory.Pair(UserDirectory.id(pair.userId()), UserDirectory.id(pair.friendId())))
                .toList();
        return ok(friends.check(pairs).stream()
                .map(check ->
                        new FriendCheckResponse(check.userId(), check.friendId(), check.friends(), check.reason()))
                .toList());
    }

    @PostMapping("/agents/batch")
    public ApiResponse<List<AgentSummary>> agents(@Valid @RequestBody AgentBatchRequest request) {
        return ok(agents.batch(request.ids()));
    }

    @PostMapping("/friends/remarks")
    public ApiResponse<List<FriendRemark>> friendRemarks(@Valid @RequestBody FriendRemarksRequest request) {
        if (request.pairs().isEmpty()) {
            return ok(List.of());
        }
        var pairs = request.pairs().stream()
                .map(pair ->
                        new FriendDirectory.Pair(UserDirectory.id(pair.userId()), UserDirectory.id(pair.friendId())))
                .toList();
        return ok(friends.remarks(pairs).stream()
                .map(remark -> new FriendRemark(
                        Long.toString(remark.userId()), Long.toString(remark.friendId()), remark.remark()))
                .toList());
    }

    /** The friend IDs of several users from their cached lists, in request order. */
    @PostMapping("/friends/lists")
    public ApiResponse<List<FriendList>> friendLists(@Valid @RequestBody FriendListsRequest request) {
        var cursors = request.users().stream()
                .map(user -> new FriendDirectory.Cursor(UserDirectory.id(user.userId()), Long.parseLong(user.after())))
                .toList();
        return ok(friends.lists(cursors).stream()
                .map(page -> new FriendList(
                        Long.toString(page.userId()),
                        page.friendIds().stream().map(id -> Long.toString(id)).toList(),
                        page.next() == null ? null : Long.toString(page.next())))
                .toList());
    }
}
