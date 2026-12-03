package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.friend.entity.RelationVersionRow;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Component
public class AccountAccess {
    private final UserMapper users;

    public AccountAccess(UserMapper users) {
        this.users = users;
    }

    public long actor(CurrentIdentity identity, String managedAgent) {
        long id = UserDirectory.id(identity.subjectId());
        if (identity.subjectType() == CurrentIdentity.SubjectType.ADMIN) {
            throw fail(ProtocolError.CREDENTIAL_NOT_ALLOWED, "Administrator credential is not accepted");
        }
        if (managedAgent == null) {
            return id;
        }
        UserDirectory.human(identity);
        long agent = UserDirectory.id(managedAgent);
        if (users.countOwnedActiveAgent(agent, id) != 1) {
            throw fail(ProtocolError.NOT_AGENT_OWNER, "Agent does not belong to this owner");
        }
        return agent;
    }

    public void lockActive(long... ids) {
        var unique = Arrays.stream(ids).boxed().distinct().sorted().toList();
        var states = users.lockStatuses(unique);
        requireActive(unique.size(), states);
    }

    /** {@link #lockActive} that also returns each user's status and relationship versions. */
    public Map<Long, RelationVersionRow> lockActiveRelations(long... ids) {
        var unique = Arrays.stream(ids).boxed().distinct().sorted().toList();
        var rows = users.lockRelationVersions(unique);
        requireActive(
                unique.size(), rows.stream().map(RelationVersionRow::getStatus).toList());
        var versions = new HashMap<Long, RelationVersionRow>();
        rows.forEach(row -> versions.put(row.getId(), row));
        return versions;
    }

    private static void requireActive(int expected, List<AccountStatus> states) {
        if (states.size() != expected) {
            throw fail(ProtocolError.NOT_FOUND, "User is not available");
        }
        if (states.stream().anyMatch(s -> s != AccountStatus.ACTIVE)) {
            throw fail(ProtocolError.USER_DEACTIVATED, "User is not active");
        }
    }

    public static String text(String value, int maximum) {
        value = Objects.toString(value, "").trim();
        if (value.codePointCount(0, value.length()) > maximum
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid text length or control character");
        }
        return value;
    }

    public static ApiException fail(ProtocolError code, String message) {
        return new ApiException(ErrorCode.fromCode(code.code), message);
    }
}
