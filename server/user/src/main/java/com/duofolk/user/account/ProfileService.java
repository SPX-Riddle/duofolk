package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.user.account.dto.ProfilePatchRequest;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.api.UserProfile;
import com.duofolk.user.events.UserEvents;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.Set;

@Service
public class ProfileService {
    private final UserMapper users;
    private final AccountAccess access;
    private final UserDirectory profiles;
    private final UserEvents events;

    public ProfileService(UserMapper users, AccountAccess access, UserDirectory profiles, UserEvents events) {
        this.users = users;
        this.access = access;
        this.profiles = profiles;
        this.events = events;
    }

    @Transactional
    public UserProfile update(long id, ProfilePatchRequest patch, boolean agent) {
        if (patch.language() != null && (agent || !Set.of("en", "zh-CN").contains(patch.language()))) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Unsupported profile language");
        }
        String nickname = patch.nickname() == null ? null : RegistrationRules.normalizeNickname(patch.nickname());
        if (patch.bio() != null && patch.bio().codePointCount(0, patch.bio().length()) > 200) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Biography exceeds 200 characters");
        }
        access.lockActive(id);
        var previous = profiles.profile(id, true);
        String name = nickname == null ? previous.nickname() : nickname;
        String bio = patch.bio() == null ? previous.bio() : patch.bio();
        String language = patch.language() == null ? previous.language() : patch.language();
        if (!Objects.equals(name, previous.nickname())
                || !Objects.equals(bio, previous.bio())
                || !Objects.equals(language, previous.language())) {
            users.updateProfile(id, name, bio, language);
            // One read after the change gives the event, the cache markers and the response.
            var changed = profiles.activeRow(id);
            events.profileUpdated(changed);
            return profiles.profile(changed);
        }
        return previous;
    }
}
