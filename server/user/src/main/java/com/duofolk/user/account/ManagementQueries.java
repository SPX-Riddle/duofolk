package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.web.CursorPageRequest;
import com.duofolk.user.account.dto.ManagementUserView;
import com.duofolk.user.account.entity.AdminUserRow;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.account.model.UserType;
import com.duofolk.user.auth.RandomCredentials;
import com.duofolk.user.search.SearchIndex;
import com.duofolk.user.search.UserSearch;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Service
public class ManagementQueries {
    private final UserMapper users;
    private final SearchIndex search;

    public ManagementQueries(UserMapper users, SearchIndex search) {
        this.users = users;
        this.search = search;
    }

    public Map<String, Object> users(String q, String type, String status, String cursor, int limit) {
        String query = Objects.toString(q, "").trim();
        if (query.length() > 320 || limit < 1 || limit > 100) {
            throw invalid();
        }
        if (type != null && UserType.from(type) == null) {
            throw invalid();
        }
        if (status != null && AccountStatus.from(status) == null) {
            throw invalid();
        }
        String scope = RandomCredentials.digest(query + "|" + type + "|" + status) + ":";
        String after = cursor == null ? null : CursorPageRequest.decode(cursor);
        if (after != null && !after.startsWith(scope)) {
            throw invalid();
        }
        if (after != null) {
            after = after.substring(scope.length());
        }
        boolean nickname = !query.isEmpty() && !query.matches("[0-9]+") && !query.contains("@");
        var result = new ArrayList<ManagementUserView>();
        String next = null;
        if (nickname) {
            if (!search.exists(UserSearch.ADMIN_INDEX)) {
                throw new ApiException(ErrorCode.UNAVAILABLE, "Administrator search is rebuilding");
            }
            List<Object> position = null;
            if (after != null) {
                try {
                    position = JacksonDefaults.mapper().readValue(after, new TypeReference<List<Object>>() {});
                } catch (JacksonException malformed) {
                    throw invalid();
                }
                if (position.size() != 2) {
                    throw invalid();
                }
            }
            var hits = search.administrativeSearch(query, type, status, limit, position);
            // The index may lag behind the database: the rows are read in one statement and filtered again.
            var ids = hits.stream().map(hit -> UserDirectory.id(hit.id())).toList();
            var rows = new LinkedHashMap<Long, ManagementUserView>();
            if (!ids.isEmpty()) {
                users.adminUsersByIds(ids).forEach(row -> rows.put(row.getId(), user(row)));
            }
            for (long id : ids) {
                var user = rows.get(id);
                if (user != null
                        && (type == null || type.equals(user.type()))
                        && (status == null || status.equals(user.status()))) {
                    result.add(user);
                }
            }
            if (hits.size() == limit) {
                next = CursorPageRequest.encode(scope
                        + JacksonDefaults.mapper()
                                .writeValueAsString(hits.getLast().sort()));
            }
        } else {
            long idAfter = after == null ? 0 : UserDirectory.id(after);
            Long queryId = query.matches("[0-9]+") ? Long.parseLong(query) : null;
            String queryValue = query.isEmpty() ? null : query.toLowerCase(Locale.ROOT);
            result.addAll(users
                    .adminUsers(
                            idAfter, queryValue, queryId, UserType.from(type), AccountStatus.from(status), limit + 1)
                    .stream()
                    .map(ManagementQueries::user)
                    .toList());
            if (result.size() > limit) {
                result.removeLast();
                next = CursorPageRequest.encode(scope + result.getLast().id());
            }
        }
        var page = new LinkedHashMap<String, Object>();
        page.put("items", result);
        page.put("nextCursor", next);
        return page;
    }

    public ManagementUserView user(long id) {
        var row = users.adminUser(id);
        if (row == null) {
            throw AccountAccess.fail(ProtocolError.NOT_FOUND, "User not found");
        }
        return user(row);
    }

    public Map<String, Object> detail(long id, long agentsAfter) {
        ManagementUserView user = user(id);
        var result = JacksonDefaults.mapper().convertValue(user, new TypeReference<LinkedHashMap<String, Object>>() {});
        if (UserType.HUMAN.value().equals(user.type())) {
            var agents = new ArrayList<>(users.adminAgents(id, agentsAfter, 101).stream()
                    .map(ManagementQueries::user)
                    .toList());
            String next = null;
            if (agents.size() > 100) {
                agents.removeLast();
                next = agents.getLast().id();
            }
            result.put("agents", agents);
            result.put("agentsAfter", next);
        }
        return result;
    }

    private static ManagementUserView user(AdminUserRow row) {
        return new ManagementUserView(
                Long.toString(row.getId()),
                row.getType().value(),
                row.getNickname(),
                row.getStatus().value(),
                row.getEmail(),
                row.getOwnerId() == null ? null : Long.toString(row.getOwnerId()),
                row.getRuntimeKind(),
                row.getAgentLimit(),
                row.getBanReason(),
                row.getBannedAt(),
                row.getCreatedAt(),
                row.getBanSource() == null ? null : row.getBanSource().value(),
                row.getCleanupStatus() == null ? null : row.getCleanupStatus().value(),
                row.getAgentCount());
    }

    private static ApiException invalid() {
        return new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid administrator search or cursor");
    }
}
