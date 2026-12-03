package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.dto.InvitationView;
import com.duofolk.user.account.mapper.InviteCodeMapper;
import com.duofolk.user.account.model.RegistrationMode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static com.duofolk.user.account.AccountAccess.fail;

@Service
public class InviteService {
    private final InviteCodeMapper codes;
    private final InviteTransactions transactions;
    private final RegistrationMode mode;

    public InviteService(
            InviteCodeMapper codes,
            InviteTransactions transactions,
            @Value("${duofolk.registration-mode}") String mode) {
        this.mode = RegistrationMode.from(mode);
        if (this.mode == null) {
            throw new IllegalArgumentException("REGISTRATION_MODE must be open, invite or closed");
        }
        this.codes = codes;
        this.transactions = transactions;
    }

    public void check(String code) {
        if (mode == RegistrationMode.CLOSED) {
            throw fail(ProtocolError.REGISTRATION_CLOSED, "Registration is closed");
        }
        if (mode == RegistrationMode.INVITE && codes.countUnused(normalize(code)) != 1) {
            throw fail(ProtocolError.INVITE_CODE_INVALID, "Invitation is not available");
        }
    }

    public void claim(String code, String email, long userId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Invitation claims must share the account transaction");
        }
        if (mode == RegistrationMode.CLOSED) {
            throw fail(ProtocolError.REGISTRATION_CLOSED, "Registration is closed");
        }
        if (mode == RegistrationMode.INVITE && codes.claim(normalize(code), userId, email) != 1) {
            throw fail(ProtocolError.INVITE_CODE_INVALID, "Invitation is not available");
        }
    }

    public List<InvitationView> generate(String operationId, int count, String note) {
        if (operationId == null || !operationId.matches("[A-Za-z0-9_-]{1,128}") || count < 1 || count > 1000) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid invitation batch");
        }
        String label = AccountAccess.text(note, 200);
        return transactions.generate(operationId, count, label);
    }

    public List<InvitationView> batch(String batch) {
        return codes.listByBatch(batch).stream()
                .map(InviteTransactions::invitation)
                .toList();
    }

    /** Voids distinct normalized codes in one transaction; one missing or used code fails them all. */
    public void revokeAll(List<String> normalized) {
        transactions.revoke(normalized.stream().sorted().toList());
    }

    static String normalize(String code) {
        String value = Objects.toString(code, "").replace("-", "").trim().toUpperCase(Locale.ROOT);
        if (!value.matches("[A-HJ-NP-Z2-9]{12}")) {
            throw fail(ProtocolError.INVITE_CODE_INVALID, "Invalid invitation code");
        }
        return value;
    }
}
