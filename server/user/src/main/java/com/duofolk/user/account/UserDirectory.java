package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.account.entity.UserProfileRow;
import com.duofolk.user.account.mapper.HumanAccountMapper;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.account.model.UserType;
import com.duofolk.user.api.UserProfile;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class UserDirectory {
    private static final Duration PROFILE_TTL = Duration.ofMinutes(10);
    private final UserMapper users;
    private final HumanAccountMapper humans;
    private final String publicBaseUrl;
    private final AccountProfileCache cache;
    private final VersionedCache versioned;
    private final JsonMapper json = JacksonDefaults.mapper();

    public UserDirectory(
            UserMapper users, HumanAccountMapper humans, @Value("${duofolk.public-base-url}") String publicBaseUrl) {
        this(users, humans, publicBaseUrl, "", null, null);
    }

    @Autowired
    public UserDirectory(
            UserMapper users,
            HumanAccountMapper humans,
            @Value("${duofolk.public-base-url}") String publicBaseUrl,
            @Value("${duofolk.base-path}") String basePath,
            AccountProfileCache cache,
            VersionedCache versioned) {
        this.users = users;
        this.humans = humans;
        this.publicBaseUrl = AccountUrls.base(publicBaseUrl, basePath);
        this.cache = cache;
        this.versioned = versioned;
    }

    public UserProfile profile(long id, boolean activeOnly) {
        return profile(row(id, activeOnly));
    }

    /** The stored profile row, for a change that needs its versions as well as the profile it returns. */
    public UserProfileRow activeRow(long id) {
        return row(id, true);
    }

    private UserProfileRow row(long id, boolean activeOnly) {
        var row = users.profile(id, activeOnly);
        if (row == null) {
            throw new ApiException(ErrorCode.fromCode(ProtocolError.NOT_FOUND.code), "User is not available");
        }
        return row;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> self(long id) {
        var cached = cache == null ? null : cache.self(id);
        if (cached != null) {
            return cached;
        }
        var row = users.profile(id, true);
        if (row == null) {
            throw new ApiException(ErrorCode.fromCode(ProtocolError.NOT_FOUND.code), "User is not available");
        }
        var profile = profile(row);
        var result = new LinkedHashMap<String, Object>(JacksonDefaults.mapper().convertValue(profile, Map.class));
        if (UserType.HUMAN.value().equals(profile.type())) {
            String email = humans.selectEmail(id);
            if (email != null) {
                result.put("email", email);
            }
            if (cache != null) {
                cache.fillSelf(id, row.getStatusVersion(), row.getProfileVersion(), result);
            }
        }
        return result;
    }

    public List<UserProfile> batch(List<String> ids) {
        if (ids == null || ids.size() > 500) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "At most 500 user IDs are allowed");
        }
        var numbers = ids.stream().map(UserDirectory::id).distinct().toList();
        if (numbers.isEmpty()) {
            return List.of();
        }
        if (versioned == null) {
            return users.profiles(numbers).stream().map(this::profile).toList();
        }
        var cached = versioned.getAll(
                numbers.stream().map(AccountProfileCache::profileKey).toList());
        var profiles = new LinkedHashMap<Long, UserProfile>();
        var missing = new ArrayList<Long>();
        for (long id : numbers) {
            var data = cached.get(AccountProfileCache.profileKey(id));
            if (data == null) {
                missing.add(id);
            } else {
                profiles.put(id, json.convertValue(data, UserProfile.class));
            }
        }
        if (!missing.isEmpty()) {
            var fills = new ArrayList<VersionedCache.Entry>();
            for (var row : users.profiles(missing)) {
                var profile = profile(row);
                profiles.put(row.getId(), profile);
                fills.add(VersionedCache.Entry.of(
                        AccountProfileCache.profileKey(row.getId()),
                        row.getStatusVersion(),
                        row.getProfileVersion(),
                        json.convertValue(profile, Map.class)));
            }
            versioned.fillAll(fills, PROFILE_TTL);
        }
        return numbers.stream().filter(profiles::containsKey).map(profiles::get).toList();
    }

    public UserProfile profile(UserProfileRow row) {
        return new UserProfile(
                Long.toString(row.getId()),
                row.getType().value(),
                row.getNickname(),
                row.getLanguage(),
                row.getAvatarKey() == null ? null : publicBaseUrl + "/files/avatars/" + row.getAvatarKey(),
                row.getBio(),
                row.getOwnerId() == null
                        ? null
                        : new UserProfile.Owner(Long.toString(row.getOwnerId()), row.getOwnerNickname()),
                row.getStatus().value());
    }

    public static long id(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]{0,18}")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid user ID");
        }
    }

    public static long human(CurrentIdentity identity) {
        if (identity.subjectType() != CurrentIdentity.SubjectType.HUMAN) {
            throw new ApiException(
                    ErrorCode.fromCode(ProtocolError.CREDENTIAL_NOT_ALLOWED.code), "Human account required");
        }
        return id(identity.subjectId());
    }
}
