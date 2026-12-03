package com.duofolk.user.search;

import com.duofolk.user.account.entity.UserProfileRow;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.search.entity.SearchEventRow;
import com.duofolk.user.search.mapper.OutboxEventMapper;
import com.duofolk.user.search.mapper.UserSearchReceiptMapper;
import com.duofolk.user.search.mapper.UserSearchStateMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Writes the user search indices from the database. Nothing here locks a row or opens a transaction around the
 * index calls (09 section 5.3): the synchronization runs on the replica holding its lease, the documents carry
 * external versions, so a write repeated or reordered by a second writer keeps the newer profile, and a receipt
 * written twice is ignored.
 */
@Service
public class UserSearchTransactions {
    private static final Set<String> INDEXED_EVENTS = Set.of(
            "UserRegistered",
            "ProfileUpdated",
            "UserDeactivated",
            "AgentCreated",
            "AgentStatusChanged",
            "UserStatusChanged");
    static final int PAGE = 100;
    private final UserMapper users;
    private final UserSearchStateMapper states;
    private final UserSearchReceiptMapper receipts;
    private final OutboxEventMapper outbox;
    private final SearchIndex index;

    public UserSearchTransactions(
            UserMapper users,
            UserSearchStateMapper states,
            UserSearchReceiptMapper receipts,
            OutboxEventMapper outbox,
            SearchIndex index) {
        this.users = users;
        this.states = states;
        this.receipts = receipts;
        this.outbox = outbox;
        this.index = index;
    }

    /** One page of the rebuild, then the indexed events without a receipt; the state row keeps the cursor. */
    public void synchronize() {
        var state = states.findSingleton();
        long after = state.getScanId();
        boolean ready = state.isReady();
        if (!UserSearch.INDEX.equals(state.getIndexName())
                || !index.exists(UserSearch.INDEX)
                || !index.exists(UserSearch.ADMIN_INDEX)) {
            if (!index.exists(UserSearch.INDEX)) {
                index.create(UserSearch.INDEX);
            }
            if (!index.exists(UserSearch.ADMIN_INDEX)) {
                index.create(UserSearch.ADMIN_INDEX);
            }
            states.reset(UserSearch.INDEX);
            after = 0;
            ready = false;
        }
        if (!ready) {
            var ids = users.listIdsAfter(after, PAGE);
            index(ids);
            if (ids.size() < PAGE) {
                index.refresh(UserSearch.INDEX);
                index.refresh(UserSearch.ADMIN_INDEX);
                states.setReady(ids.isEmpty() ? after : ids.getLast());
            } else {
                states.setScan(ids.getLast());
            }
        }
        var events = outbox.findUnindexed();
        if (!events.isEmpty()) {
            index(events.stream()
                    .map(event -> Long.parseLong(event.getAggregateId()))
                    .distinct()
                    .toList());
            receipts.insertReceipts(
                    events.stream().map(SearchEventRow::getEventId).toList());
        }
    }

    /**
     * Events received from MQ, in four statements and one bulk request whatever their number. Returns the events the
     * broker may forget: none while the indices are being rebuilt, and not an event that is not committed yet, so the
     * broker delivers those again.
     */
    public Set<String> consume(List<String> eventIds) {
        if (eventIds.isEmpty()) {
            return Set.of();
        }
        var state = states.findSingleton();
        if (!state.isReady() || !index.exists(UserSearch.INDEX) || !index.exists(UserSearch.ADMIN_INDEX)) {
            return Set.of();
        }
        var events = outbox.findEvents(eventIds);
        var indexed = events.stream()
                .filter(event -> INDEXED_EVENTS.contains(event.getEventType()))
                .toList();
        var done = indexed.isEmpty()
                ? Set.<String>of()
                : Set.copyOf(receipts.findIndexed(
                        indexed.stream().map(SearchEventRow::getEventId).toList()));
        var pending = indexed.stream()
                .filter(event -> !done.contains(event.getEventId()))
                .toList();
        if (!pending.isEmpty()) {
            index(pending.stream()
                    .map(event -> Long.parseLong(event.getAggregateId()))
                    .distinct()
                    .toList());
            receipts.insertReceipts(
                    pending.stream().map(SearchEventRow::getEventId).toList());
        }
        return events.stream().map(SearchEventRow::getEventId).collect(Collectors.toSet());
    }

    /** The users' rows in one statement, then their documents in one bulk request. */
    private void index(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return;
        }
        var writes = new ArrayList<SearchIndex.Write>();
        for (UserProfileRow row : users.profiles(List.copyOf(ids))) {
            String id = Long.toString(row.getId());
            long version = row.getProfileVersion() + row.getStatusVersion();
            writes.add(new SearchIndex.Write(
                    UserSearch.ADMIN_INDEX,
                    id,
                    version,
                    Map.of(
                            "id", id,
                            "nickname", row.getNickname(),
                            "type", row.getType().value(),
                            "status", row.getStatus().value())));
            writes.add(new SearchIndex.Write(
                    UserSearch.INDEX,
                    id,
                    version,
                    row.getStatus() == AccountStatus.ACTIVE
                            ? Map.of("id", id, "nickname", row.getNickname(), "bio", row.getBio())
                            : null));
        }
        index.writeAll(writes);
    }
}
