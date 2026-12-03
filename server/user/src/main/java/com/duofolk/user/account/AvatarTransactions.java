package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.api.UserProfile;
import com.duofolk.user.events.UserEvents;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AvatarTransactions {
    private final UserMapper users;
    private final UserDirectory directory;
    private final UserEvents events;
    private final AvatarFiles files;

    public AvatarTransactions(UserMapper users, UserDirectory directory, UserEvents events, AvatarFiles files) {
        this.users = users;
        this.directory = directory;
        this.events = events;
        this.files = files;
    }

    /**
     * Points the account at its newly written file. The row lock orders this change with any other change of the
     * profile, so the cache markers carry the version this change produced; the previous file is deleted after
     * commit.
     */
    @Transactional
    public UserProfile upload(long id, String key) {
        var row = users.lockProfile(id);
        if (row == null) {
            throw new ApiException(ErrorCode.fromCode(ProtocolError.NOT_FOUND.code), "User is not available");
        }
        String previous = row.getAvatarKey();
        users.updateAvatar(id, key);
        row.setAvatarKey(key);
        row.setProfileVersion(row.getProfileVersion() + 1);
        events.fenceProfile(row);
        files.deleteAfterCommit(previous);
        return directory.profile(row);
    }
}
