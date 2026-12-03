package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.web.CursorPageRequest;
import com.duofolk.user.account.dto.InvitationView;
import com.duofolk.user.account.dto.ManagementCommand;
import com.duofolk.user.account.mapper.AccountAdminOperationMapper;
import com.duofolk.user.account.mapper.InviteBatchMapper;
import com.duofolk.user.account.mapper.InviteCodeMapper;
import com.duofolk.user.account.mapper.UserManagementReceiptMapper;
import com.duofolk.user.account.model.InviteStatus;
import com.duofolk.user.auth.RandomCredentials;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

@Service
public class ManagementWrites {
    private final UserManagementReceiptMapper receipts;
    private final AccountAdminOperationMapper accountReceipts;
    private final InviteBatchMapper batches;
    private final InviteCodeMapper codes;
    private final ManagementWriteTransactions transactions;
    private final AccountAdministration accounts;
    private final InviteService invites;

    public ManagementWrites(
            UserManagementReceiptMapper receipts,
            AccountAdminOperationMapper accountReceipts,
            InviteBatchMapper batches,
            InviteCodeMapper codes,
            ManagementWriteTransactions transactions,
            AccountAdministration accounts,
            InviteService invites) {
        this.receipts = receipts;
        this.accountReceipts = accountReceipts;
        this.batches = batches;
        this.codes = codes;
        this.transactions = transactions;
        this.accounts = accounts;
        this.invites = invites;
    }

    public Object execute(ManagementCommand body) {
        if (body.operationId() == null || !body.operationId().matches("[A-Za-z0-9_-]{1,100}")) {
            throw invalid();
        }
        return switch (Objects.toString(body.action(), "")) {
            case "ban", "unban" -> {
                accounts.status(
                        UserDirectory.id(body.userId()),
                        body.operationId(),
                        "ban".equals(body.action()),
                        body.reason());
                yield receipt(body.operationId(), body.action());
            }
            case "agentLimit" ->
                atomic(body, () -> {
                    accounts.limit(UserDirectory.id(body.userId()), body.limit());
                    var value = new LinkedHashMap<String, Object>();
                    value.put("userId", body.userId());
                    value.put("limit", body.limit());
                    return value;
                });
            case "inviteCreate" -> {
                var created =
                        invites.generate(body.operationId(), body.count() == null ? 0 : body.count(), body.note());
                yield Map.of(
                        "batchId",
                        body.operationId(),
                        "codes",
                        created.stream().map(InvitationView::code).toList());
            }
            case "inviteVoid" -> atomic(body, () -> revoke(body));
            default -> throw invalid();
        };
    }

    public Object receipt(String operation, String action) {
        if ("inviteCreate".equals(action)) {
            if (batches.countById(operation) == 0) {
                throw missing();
            }
            return Map.of(
                    "batchId",
                    operation,
                    "codes",
                    invites.batch(operation).stream().map(InvitationView::code).toList());
        }
        String result;
        if (Set.of("ban", "unban").contains(action)) {
            var row = accountReceipts.selectById(operation);
            if (row == null || !action.equals(row.getAction()) || row.getResultJson() == null) {
                throw missing();
            }
            result = row.getResultJson();
        } else {
            var row = receipts.selectById(operation);
            if (row == null || !action.equals(row.getAction()) || row.getResultJson() == null) {
                throw missing();
            }
            result = row.getResultJson();
        }
        return JacksonDefaults.mapper().readTree(result);
    }

    private Object atomic(ManagementCommand body, Supplier<Object> mutation) {
        return transactions.atomic(body, mutation);
    }

    private Object revoke(ManagementCommand body) {
        if ((body.batchId() == null) == (body.codes() == null)) {
            throw invalid();
        }
        if (body.batchId() != null) {
            return Map.of("voided", codes.revokeUnusedByBatch(body.batchId()));
        }
        if (body.codes().isEmpty() || body.codes().size() > 1000) {
            throw invalid();
        }
        List<String> selected =
                body.codes().stream().map(InviteService::normalize).distinct().toList();
        if (selected.size() != body.codes().size()) {
            throw invalid();
        }
        invites.revokeAll(selected);
        return Map.of("voided", selected.size());
    }

    public Map<String, Object> list(String batch, String state, String cursor, int limit) {
        if (limit < 1
                || limit > 100
                || state != null && !Set.of("unused", "used", "void").contains(state)) {
            throw invalid();
        }
        String scope = RandomCredentials.digest(Objects.toString(batch, "") + "|" + Objects.toString(state, "")) + ":";
        String after = cursor == null ? "" : CursorPageRequest.decode(cursor);
        if (cursor != null) {
            if (!after.startsWith(scope)) {
                throw invalid();
            }
            after = after.substring(scope.length());
            if (!after.matches("[A-HJ-NP-Z2-9]{12}")) {
                throw invalid();
            }
        }
        InviteStatus filter =
                state == null ? null : "void".equals(state) ? InviteStatus.REVOKED : InviteStatus.from(state);
        var rows = new ArrayList<>(codes.list(batch, filter, after, limit + 1));
        String next = null;
        if (rows.size() > limit) {
            rows.removeLast();
            next = CursorPageRequest.encode(scope + rows.getLast().getCode());
        }
        var items = rows.stream()
                .map(row -> {
                    var item = new LinkedHashMap<String, Object>();
                    item.put(
                            "code",
                            row.getCode().substring(0, 4) + "-"
                                    + row.getCode().substring(4, 8) + "-"
                                    + row.getCode().substring(8));
                    item.put("batchId", row.getBatchId());
                    item.put(
                            "status",
                            row.getStatus() == InviteStatus.REVOKED
                                    ? "void"
                                    : row.getStatus().value());
                    item.put("note", row.getNote());
                    item.put("usedEmail", row.getUsedEmail());
                    item.put("usedAt", row.getUsedAt());
                    return item;
                })
                .toList();
        var page = new LinkedHashMap<String, Object>();
        page.put("items", items);
        page.put("nextCursor", next);
        return page;
    }

    private static ApiException invalid() {
        return new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid management operation");
    }

    private static ApiException missing() {
        return AccountAccess.fail(ProtocolError.NOT_FOUND, "Operation receipt not found");
    }
}
