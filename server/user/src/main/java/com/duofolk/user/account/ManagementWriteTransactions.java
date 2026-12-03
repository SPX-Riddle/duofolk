package com.duofolk.user.account;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.dto.ManagementCommand;
import com.duofolk.user.account.mapper.UserManagementReceiptMapper;
import com.duofolk.user.auth.RandomCredentials;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.function.Supplier;

@Service
public class ManagementWriteTransactions {
    private final UserManagementReceiptMapper receipts;

    public ManagementWriteTransactions(UserManagementReceiptMapper receipts) {
        this.receipts = receipts;
    }

    @Transactional
    public Object atomic(ManagementCommand body, Supplier<Object> mutation) {
        String digest = RandomCredentials.digest(JacksonDefaults.mapper().writeValueAsString(body));
        receipts.insertOnDuplicate(body.operationId(), body.action(), digest);
        var existing = receipts.lockById(body.operationId());
        if (!body.action().equals(existing.getAction()) || !digest.equals(existing.getRequestDigest())) {
            throw AccountAccess.fail(ProtocolError.IDEMPOTENCY_CONFLICT, "Management operation differs");
        }
        if (existing.getResultJson() != null) {
            return JacksonDefaults.mapper().readTree(existing.getResultJson());
        }
        Object result = mutation.get();
        receipts.updateResult(body.operationId(), JacksonDefaults.mapper().writeValueAsString(result));
        return result;
    }
}
