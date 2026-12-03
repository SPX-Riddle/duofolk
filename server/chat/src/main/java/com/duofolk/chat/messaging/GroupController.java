package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.dto.CreateGroupRequest;
import com.duofolk.chat.messaging.dto.InviteMembersRequest;
import com.duofolk.chat.messaging.dto.RenameRequest;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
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

import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.common.web.ApiResponses.ok;

/** Group creation and membership; group conversations live under {@code /conversations}. */
@RestController
@RequestMapping("/api/v1")
public class GroupController {
    private final GroupService groups;

    public GroupController(GroupService groups) {
        this.groups = groups;
    }

    @PostMapping("/groups")
    public ApiResponse<?> create(CurrentIdentity identity, @Valid @RequestBody CreateGroupRequest request) {
        return ok(map("conversationId", Long.toString(groups.create(ChatActor.from(identity), request))));
    }

    @PostMapping("/conversations/{conversation}/members")
    public ApiResponse<?> invite(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @Valid @RequestBody InviteMembersRequest request) {
        groups.invite(ChatActor.from(identity), id(conversation), request.memberIds());
        return ok(null);
    }

    @GetMapping("/conversations/{conversation}/members")
    public ApiResponse<?> members(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @RequestParam(required = false) String asAgent) {
        return ok(groups.members(ChatActor.from(identity), id(conversation), asAgent));
    }

    @DeleteMapping("/conversations/{conversation}/members/{user}")
    public ApiResponse<?> remove(
            CurrentIdentity identity, @PathVariable String conversation, @PathVariable String user) {
        groups.remove(ChatActor.from(identity), id(conversation), id(user), true);
        return ok(null);
    }

    @PostMapping("/conversations/{conversation}/leave")
    public ApiResponse<?> leave(
            CurrentIdentity identity,
            @PathVariable String conversation,
            @RequestParam(required = false) String asAgent) {
        groups.leave(ChatActor.from(identity), id(conversation), asAgent);
        return ok(null);
    }

    @PostMapping("/conversations/{conversation}/dissolve")
    public ApiResponse<?> dissolve(CurrentIdentity identity, @PathVariable String conversation) {
        groups.dissolve(ChatActor.from(identity), id(conversation));
        return ok(null);
    }

    @PatchMapping("/conversations/{conversation}")
    public ApiResponse<?> rename(
            CurrentIdentity identity, @PathVariable String conversation, @Valid @RequestBody RenameRequest request) {
        groups.rename(ChatActor.from(identity), id(conversation), request.name());
        return ok(null);
    }
}
