package com.duofolk.admin;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.duofolk.admin.dto.AdminCreatedView;
import com.duofolk.admin.dto.AdminView;
import com.duofolk.admin.entity.AdminAccountDO;
import com.duofolk.admin.mapper.AdminAccountMapper;
import com.duofolk.admin.mapper.AdminOperationMapper;
import com.duofolk.admin.mapper.AuthMutationMapper;
import com.duofolk.admin.model.AdminRole;
import com.duofolk.admin.model.AdminStatus;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static com.duofolk.common.core.protocol.ProtocolError.ADMIN_LOGIN_FAILED;
import static com.duofolk.common.core.protocol.ProtocolError.LAST_SUPER_ADMIN;
import static com.duofolk.common.core.protocol.ProtocolError.NOT_FOUND;
import static com.duofolk.common.core.protocol.ProtocolError.SUPER_ADMIN_PASSWORD_SELF_ONLY;

/** Account mutations persist intent before blocking Redis and never persist passwords for replay. */
@Service
public class AdminAccounts {
    private static final Logger LOG = LoggerFactory.getLogger(AdminAccounts.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private final AdminAccountMapper accounts;
    private final AuthMutationMapper mutations;
    private final AdminOperationMapper operations;
    private final AdminTransactions transactions;
    private final AdminSessions sessions;
    private final PasswordEncoder passwords;

    public AdminAccounts(
            AdminAccountMapper accounts,
            AuthMutationMapper mutations,
            AdminOperationMapper operations,
            AdminTransactions transactions,
            AdminSessions sessions,
            PasswordEncoder passwords) {
        this.accounts = accounts;
        this.mutations = mutations;
        this.operations = operations;
        this.transactions = transactions;
        this.sessions = sessions;
        this.passwords = passwords;
    }

    public void initialize(String username, String password) {
        if (transactions.countSuperAdmins() > 0) {
            return;
        }
        username(username);
        password(password);
        String hash = passwords.encode(password);
        transactions.bootstrap(username, hash);
    }

    public AdminSessions.Issued login(String username, String password) {
        if (username == null || password == null || password.length() > 1024) {
            throw loginFailed();
        }
        var row = accounts.selectOne(
                Wrappers.lambdaQuery(AdminAccountDO.class).eq(AdminAccountDO::getUsername, username));
        if (row == null) {
            throw loginFailed();
        }
        var verified = AdminAccount.from(row);
        if (verified.status() != AdminStatus.ENABLED || !passwords.matches(password, verified.passwordHash())) {
            throw loginFailed();
        }
        return transactions.login(verified.id(), verified.passwordHash());
    }

    AdminSessions.Session authorize(String digest, boolean superAdmin, boolean allowPasswordChange) {
        return transactions.authorize(digest, superAdmin, allowPasswordChange);
    }

    public List<AdminView> list(String actor, long after, int limit) {
        authorize(actor, true, false);
        if (after < 0 || limit < 1 || limit > 100) {
            throw AdminErrors.invalid("Invalid administrator page");
        }
        return accounts.listAfter(after, limit).stream()
                .map(AdminAccount::from)
                .map(AdminAccount::view)
                .toList();
    }

    public AdminCreatedView create(String actor, String username, String role) {
        authorize(actor, true, false);
        username(username);
        var parsedRole = role(role);
        String initial = randomPassword();
        String hash = passwords.encode(initial);
        var created = transactions.create(actor, username, hash, parsedRole);
        return new AdminCreatedView(created.view(), initial);
    }

    public void update(String actor, long id, String role, String status) {
        if (role == null && status == null) {
            throw AdminErrors.invalid("A role or status is required");
        }
        AdminRole nextRole = role == null ? null : role(role);
        AdminStatus nextStatus = status == null ? null : status(status);
        change(actor, id, true, null, "updateAdmin", current -> {
            AdminRole targetRole = nextRole == null ? current.role() : nextRole;
            AdminStatus targetStatus = nextStatus == null ? current.status() : nextStatus;
            var operator = sessions.requireDigest(actor);
            if (current.role() == AdminRole.SUPER_ADMIN
                    && (targetRole != AdminRole.SUPER_ADMIN || targetStatus != AdminStatus.ENABLED)) {
                long enabled = accounts.selectCount(Wrappers.lambdaQuery(AdminAccountDO.class)
                        .eq(AdminAccountDO::getRole, AdminRole.SUPER_ADMIN)
                        .eq(AdminAccountDO::getStatus, AdminStatus.ENABLED));
                if (operator.owner().equals(Long.toString(id))
                        || (current.status() == AdminStatus.ENABLED && enabled <= 1)) {
                    throw AdminErrors.error(
                            LAST_SUPER_ADMIN,
                            "Cannot disable or demote yourself or the last enabled super administrator");
                }
            }
            accounts.update(
                    null,
                    Wrappers.lambdaUpdate(AdminAccountDO.class)
                            .eq(AdminAccountDO::getId, id)
                            .set(AdminAccountDO::getRole, targetRole)
                            .set(AdminAccountDO::getStatus, targetStatus));
        });
    }

    public void changePassword(String actor, String oldPassword, String nextPassword) {
        var source = authorize(actor, false, true);
        password(nextPassword);
        var verified = find(Long.parseLong(source.owner()));
        if (oldPassword == null
                || oldPassword.length() > 1024
                || !passwords.matches(oldPassword, verified.passwordHash())) {
            throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Incorrect password");
        }
        String hash = passwords.encode(nextPassword);
        change(actor, verified.id(), false, actor, "changePassword", current -> {
            if (!verified.passwordHash().equals(current.passwordHash())) {
                throw new ApiException(ErrorCode.CREDENTIAL_INVALID, "Password changed");
            }
            accounts.update(
                    null,
                    Wrappers.lambdaUpdate(AdminAccountDO.class)
                            .eq(AdminAccountDO::getId, current.id())
                            .set(AdminAccountDO::getPasswordHash, hash)
                            .set(AdminAccountDO::isMustChangePassword, false));
        });
    }

    public void setPassword(String actor, long id, String nextPassword) {
        authorize(actor, true, false);
        password(nextPassword);
        setEncodedPassword(actor, id, passwords.encode(nextPassword));
    }

    public String resetPassword(String actor, long id) {
        authorize(actor, true, false);
        String initial = randomPassword();
        setEncodedPassword(actor, id, passwords.encode(initial));
        return initial;
    }

    private void setEncodedPassword(String actor, long id, String hash) {
        change(actor, id, true, null, "resetPassword", current -> {
            if (current.role() == AdminRole.SUPER_ADMIN) {
                throw AdminErrors.error(
                        SUPER_ADMIN_PASSWORD_SELF_ONLY, "Super administrators manage their own passwords");
            }
            accounts.update(
                    null,
                    Wrappers.lambdaUpdate(AdminAccountDO.class)
                            .eq(AdminAccountDO::getId, id)
                            .set(AdminAccountDO::getPasswordHash, hash)
                            .set(AdminAccountDO::isMustChangePassword, true));
        });
    }

    private void change(
            String actor, long id, boolean superAdmin, String keep, String action, Consumer<AdminAccount> business) {
        String operation = UUID.randomUUID().toString();
        transactions.prepareChange(actor, id, superAdmin, keep, operation);
        try {
            transactions.commitChange(actor, id, superAdmin, keep, business, operation, action);
        } catch (RuntimeException failure) {
            try {
                abort(operation, null);
            } catch (RuntimeException deferred) {
                LOG.warn("Administrator authentication recovery deferred", deferred);
            }
            throw failure;
        }
        finish(operation);
    }

    public void finish(String operation) {
        transactions.finish(operation);
    }

    public void recover(Instant now) {
        var pending = mutations.findRecoverable(now.minusSeconds(30));
        for (String operation : pending) {
            try {
                finish(operation);
                abort(operation, now.minusSeconds(30));
            } catch (RuntimeException failure) {
                LOG.warn("Administrator authentication recovery deferred for {}", operation, failure);
            }
        }
    }

    public void prune(Instant now, int retentionDays) {
        if (retentionDays < 1 || retentionDays > 3650) {
            throw new IllegalArgumentException("Admin operation retention must be 1..3650 days");
        }
        var cutoff = now.minus(Duration.ofDays(retentionDays));
        // Pending work is never removed by retention, even when an outage lasts longer than the configured period.
        operations.deleteTerminalBefore(cutoff);
        mutations.deleteTerminalBefore(cutoff);
    }

    private void abort(String operation, Instant olderThan) {
        transactions.abort(operation, olderThan);
    }

    private AdminAccount find(long id) {
        var row = accounts.selectById(id);
        if (row == null) {
            throw AdminErrors.error(NOT_FOUND, "Administrator not found");
        }
        return AdminAccount.from(row);
    }

    void lockAdministration() {
        transactions.lockAdministration();
    }

    static void username(String value) {
        if (value == null || !value.matches("[a-z0-9_-]{3,32}")) {
            throw AdminErrors.invalid("Username must contain 3..32 lowercase letters, digits, hyphens or underscores");
        }
    }

    static void password(String value) {
        if (value == null
                || value.codePointCount(0, value.length()) < 15
                || value.codePointCount(0, value.length()) > 128) {
            throw AdminErrors.invalid("Password must contain 15..128 characters");
        }
    }

    private static AdminRole role(String value) {
        var role = AdminRole.from(value);
        if (role == null) {
            throw AdminErrors.invalid("Invalid administrator role");
        }
        return role;
    }

    private static AdminStatus status(String value) {
        var status = AdminStatus.from(value);
        if (status == null) {
            throw AdminErrors.invalid("Invalid administrator status");
        }
        return status;
    }

    private static String randomPassword() {
        byte[] value = new byte[12];
        RANDOM.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    static ApiException loginFailed() {
        return AdminErrors.error(ADMIN_LOGIN_FAILED, "Administrator login failed");
    }
}
