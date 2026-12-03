package com.duofolk.user.search;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.Page;
import com.duofolk.common.web.CursorPageRequest;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.api.UserProfile;
import com.duofolk.user.auth.AuthRateLimits;
import com.duofolk.user.auth.RandomCredentials;
import com.duofolk.user.search.mapper.UserSearchStateMapper;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Service
public class UserSearch {
    static final String INDEX = "duofolk-users-v1";
    public static final String ADMIN_INDEX = "duofolk-admin-users-v1";
    private final UserSearchStateMapper states;
    private final UserSearchTransactions transactions;
    private final SearchIndex index;
    private final UserDirectory directory;
    private final AuthRateLimits rates;

    public UserSearch(
            UserSearchStateMapper states,
            UserSearchTransactions transactions,
            SearchIndex index,
            UserDirectory directory,
            AuthRateLimits rates) {
        this.states = states;
        this.transactions = transactions;
        this.index = index;
        this.directory = directory;
        this.rates = rates;
    }

    public void synchronize() {
        transactions.synchronize();
    }

    public boolean consume(String eventId) {
        return transactions.consume(List.of(eventId)).contains(eventId);
    }

    /** The events among these that are indexed or need no index, so the broker may forget them. */
    public Set<String> consume(List<String> eventIds) {
        return transactions.consume(eventIds);
    }

    public Page<UserProfile> search(long actor, String query, String cursor, Integer limit) {
        if (query == null || query.isBlank() || query.codePointCount(0, query.length()) > 200) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid search query");
        }
        rates.check("user-search", Long.toString(actor), 60);
        var page = CursorPageRequest.of(cursor, limit);
        var state = states.findSingleton();
        if (!state.isReady() || !INDEX.equals(state.getIndexName())) {
            return new Page<>(List.of(), null);
        }
        if (!index.exists(INDEX)) {
            states.disable();
            return new Page<>(List.of(), null);
        }
        String scope = actor + ":" + RandomCredentials.digest(query) + ":";
        List<Object> after = null;
        var json = JacksonDefaults.mapper();
        if (cursor != null) {
            String decoded = CursorPageRequest.decode(cursor);
            if (!decoded.startsWith(scope)) {
                throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Cursor belongs to another search");
            }
            try {
                after = json.readValue(decoded.substring(scope.length()), new TypeReference<List<Object>>() {});
            } catch (JacksonException malformed) {
                throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid search cursor");
            }
        }
        if (after != null && after.isEmpty()) {
            after = null;
        }
        var result = new ArrayList<UserProfile>();
        String exact = null;
        // A numeric query is first matched exactly against user IDs, from the profile cache.
        if (query.matches("[1-9][0-9]{0,18}")
                && (query.length() < 19 || query.compareTo(Long.toString(Long.MAX_VALUE)) <= 0)) {
            var match = active(List.of(query));
            if (!match.isEmpty()) {
                exact = query;
                if (cursor == null) {
                    result.addAll(match);
                }
            }
        }
        int available = page.limit() - result.size();
        if (available == 0) {
            return new Page<>(result, CursorPageRequest.encode(scope + "[]"));
        }
        var hits = index.search(INDEX, query, available, after);
        String skipped = exact;
        result.addAll(active(hits.stream()
                .map(SearchIndex.Hit::id)
                .filter(id -> !id.equals(skipped))
                .toList()));
        String next = hits.size() == available
                ? CursorPageRequest.encode(scope
                        + JacksonDefaults.mapper()
                                .writeValueAsString(hits.getLast().sort()))
                : null;
        return new Page<>(result, next);
    }

    /** The profiles of the active users among these IDs, in their order: one cache read and at most one query. */
    private List<UserProfile> active(List<String> ids) {
        return directory.batch(ids).stream()
                .filter(profile -> AccountStatus.ACTIVE.value().equals(profile.status()))
                .toList();
    }
}
