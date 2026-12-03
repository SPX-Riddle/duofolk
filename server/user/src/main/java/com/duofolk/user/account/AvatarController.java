package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.api.UserProfile;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Objects;
import java.util.Set;

import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1")
public class AvatarController {
    private final AvatarService avatars;
    private final AccountAccess access;

    public AvatarController(AvatarService avatars, AccountAccess access) {
        this.avatars = avatars;
        this.access = access;
    }

    @PutMapping({"/me/avatar", "/agents/{agentId}/avatar"})
    public ApiResponse<UserProfile> upload(
            CurrentIdentity identity, @PathVariable(required = false) String agentId, HttpServletRequest request)
            throws IOException {
        UserDirectory.human(identity);
        long target = access.actor(identity, agentId);
        if (!Set.of("image/png", "image/jpeg", "image/webp").contains(Objects.toString(request.getContentType(), ""))) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Unsupported avatar content type");
        }
        if (request.getContentLengthLong() > AvatarService.MAX_BYTES) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Avatar exceeds 20 MiB");
        }
        return ok(avatars.upload(target, request.getInputStream().readNBytes(AvatarService.MAX_BYTES + 1)));
    }
}
