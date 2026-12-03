package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.dto.InvitationView;
import com.duofolk.user.account.entity.InviteCodeDO;
import com.duofolk.user.account.mapper.InviteBatchMapper;
import com.duofolk.user.account.mapper.InviteCodeMapper;
import com.duofolk.user.account.model.InviteStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;

import static com.duofolk.user.account.AccountAccess.fail;

@Service
public class InviteTransactions {
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private final InviteBatchMapper batches;
    private final InviteCodeMapper codes;
    private final SecureRandom random = new SecureRandom();

    public InviteTransactions(InviteBatchMapper batches, InviteCodeMapper codes) {
        this.batches = batches;
        this.codes = codes;
    }

    @Transactional
    public List<InvitationView> generate(String operationId, int count, String label) {
        batches.insertOnDuplicate(operationId, count, label);
        var existing = batches.lockById(operationId);
        if (existing.getRequestedCount() != count || !label.equals(existing.getNote())) {
            throw fail(ProtocolError.IDEMPOTENCY_CONFLICT, "Invitation operation content differs");
        }
        if (codes.countByBatch(operationId) == 0) {
            // One statement inserts the whole batch; a code taken by another batch is skipped and drawn again,
            // which with 60 random bits practically never needs a second statement.
            int missing = count;
            for (int tries = 0; missing > 0; tries++) {
                if (tries == 8) {
                    throw new ApiException(ErrorCode.UNAVAILABLE, "Please retry invitation generation");
                }
                var drawn = new LinkedHashSet<String>();
                while (drawn.size() < missing) {
                    drawn.add(randomCode());
                }
                missing -= codes.insertCodes(List.copyOf(drawn), operationId);
            }
        }
        return codes.listByBatch(operationId).stream()
                .map(InviteTransactions::invitation)
                .toList();
    }

    /**
     * Voids the given normalized codes, sorted, in two statements: their states under lock, then one update. The
     * first code in order that is missing or already used fails the whole request.
     */
    @Transactional
    public void revoke(List<String> normalized) {
        var states = new HashMap<String, InviteStatus>();
        for (var row : codes.lockStatuses(normalized)) {
            states.put(row.getCode(), row.getStatus());
        }
        for (String code : normalized) {
            var state = states.get(code);
            if (state == null) {
                throw fail(ProtocolError.INVITE_CODE_INVALID, "Invitation not found");
            }
            if (state == InviteStatus.USED) {
                throw fail(ProtocolError.INVITE_CODE_ALREADY_USED, "Invitation is already used");
            }
        }
        codes.updateStatuses(normalized, InviteStatus.REVOKED);
    }

    static InvitationView invitation(InviteCodeDO row) {
        return new InvitationView(
                display(row.getCode()), row.getBatchId(), row.getStatus().value(), row.getUsedEmail(), row.getUsedAt());
    }

    private String randomCode() {
        var text = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            text.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return text.toString();
    }

    private static String display(String code) {
        return code.substring(0, 4) + "-" + code.substring(4, 8) + "-" + code.substring(8);
    }
}
