package com.duofolk.user.account;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.account.dto.ProfilePatchRequest;
import com.duofolk.user.api.UserProfile;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1")
public class ProfileController {
    private final ProfileService profiles;
    private final UserDirectory users;
    private final AccountAccess access;

    public ProfileController(ProfileService profiles, UserDirectory users, AccountAccess access) {
        this.profiles = profiles;
        this.users = users;
        this.access = access;
    }

    @PatchMapping("/me")
    public ApiResponse<UserProfile> update(CurrentIdentity identity, @Valid @RequestBody ProfilePatchRequest patch) {
        return ok(profiles.update(UserDirectory.human(identity), patch, false));
    }

    @PatchMapping("/agents/{agentId}")
    public ApiResponse<UserProfile> agent(
            CurrentIdentity identity, @PathVariable String agentId, @Valid @RequestBody ProfilePatchRequest patch) {
        return ok(profiles.update(access.actor(identity, agentId), patch, true));
    }

    @GetMapping("/users/{id}")
    public ApiResponse<UserProfile> profile(@PathVariable String id) {
        return ok(users.profile(UserDirectory.id(id), true));
    }
}
