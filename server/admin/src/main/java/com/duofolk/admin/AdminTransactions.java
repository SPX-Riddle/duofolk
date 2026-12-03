package com.duofolk.admin;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.duofolk.admin.entity.AdminAccountDO;
import com.duofolk.admin.entity.AuthMutationDO;
import com.duofolk.admin.mapper.AdminAccountLockMapper;
import com.duofolk.admin.mapper.AdminAccountMapper;
import com.duofolk.admin.mapper.AdminOperationMapper;
import com.duofolk.admin.mapper.AuthMutationMapper;
import com.duofolk.admin.model.AdminRole;
import com.duofolk.admin.model.AdminStatus;
import com.duofolk.admin.model.AuthMutationState;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.data.IdGenerator;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Consumer;

import static com.duofolk.common.core.protocol.ProtocolError.ADMIN_ROLE_REQUIRED;
import static com.duofolk.common.core.protocol.ProtocolError.NOT_FOUND;
import static com.duofolk.common.core.protocol.ProtocolError.PASSWORD_CHANGE_REQUIRED;

/** Short database transactions shared by the administrator account flows. */
@Service
public class AdminTransactions {
    private final AdminAccountMapper accounts;
    private final AdminAccountLockMapper locks;
    private final AuthMutationMapper mutations;
    private final AdminOperationMapper operations;
    private final AdminSessions sessions;
    private final IdGenerator ids;

    public AdminTransactions(
            AdminAccountMapper accounts,
            AdminAccountLockMapper locks,
            AuthMutationMapper mutations,
            AdminOperationMapper operations,
            AdminSessions sessions,
            IdGenerator ids) {
        this.accounts = accounts;
        this.locks = locks;
        this.mutations = mutations;
        this.operations = operations;
        this.sessions = sessions;
        this.ids = ids;
    }

    @Transactional
    public void bootstrap(String username, String hash) {
        lockAdministration();
        if (countSuperAdmins() == 0) {
            insert(username, hash, AdminRole.SUPER_ADMIN);
        }
    }

    @Transactional
    public AdminSessions.Issued login(long id, String passwordHash) {
        var current = lock(id);
        if (current.status() != AdminStatus.ENABLED || !passwordHash.equals(current.passwordHash())) {
            throw AdminAccounts.loginFailed();
        }
        ensureNoMutation(id);
        return sessions.issue(current);
    }

    @Transactional
    public AdminAccount create(String actor, String username, String hash, AdminRole role) {
        lockAdministration();
        var operator = authorize(actor, true, false);
        var created = insert(username, hash, role);
        operations.insertAudit(
                UUID.randomUUID().toString(), Long.parseLong(operator.owner()), "createAdmin", created.id());
        return created;
    }

    @Transactional
    public void prepareChange(String actor, long id, boolean superAdmin, String keep, String operation) {
        lockAdministration();
        var operator = authorize(actor, superAdmin, keep != null);
        if (keep != null && !operator.owner().equals(Long.toString(id))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Session belongs to another administrator");
        }
        var account = lock(id);
        ensureNoMutation(id);
        String previous = sessions.guard(id);
        if (!previous.isEmpty() && !previous.startsWith("active:" + account.version() + ":")) {
            throw AdminErrors.unavailable();
        }
        var mutation = new AuthMutationDO();
        mutation.setMutationId(operation);
        mutation.setSubjectId(id);
        mutation.setBaseVersion(account.version());
        mutation.setNextVersion(account.version() + 1);
        mutation.setPreviousGuard(previous);
        mutation.setNextGuard(AdminSessions.newGuard(account.version() + 1));
        mutation.setKeepDigest(keep);
        mutations.insertPrepared(mutation);
    }

    @Transactional
    public void commitChange(
            String actor,
            long id,
            boolean superAdmin,
            String keep,
            Consumer<AdminAccount> business,
            String operation,
            String action) {
        lockAdministration();
        var operator = authorize(actor, superAdmin, keep != null);
        var account = lock(id);
        var mutation = mutation(operation);
        if (mutation.state() != AuthMutationState.PREPARED || account.version() != mutation.base()) {
            throw AdminErrors.unavailable();
        }
        // Check all business invariants before blocking the actor's own guard.
        business.accept(account);
        if (!sessions.block(id, operation, mutation.previous())) {
            throw AdminErrors.unavailable();
        }
        accounts.bumpAuthVersion(id, mutation.nextVersion());
        mutations.markState(operation, AuthMutationState.COMMITTED);
        operations.insertAudit(operation, Long.parseLong(operator.owner()), action, id);
        operations.markPending(operation);
    }

    @Transactional
    public void finish(String operation) {
        var initial = mutation(operation);
        var account = lock(initial.owner());
        var mutation = mutation(operation);
        if (mutation.state() != AuthMutationState.COMMITTED) {
            return;
        }
        if (account.version() != mutation.nextVersion()) {
            throw AdminErrors.unavailable();
        }
        if (!sessions.finish(account.id(), operation, mutation.previous(), mutation.next(), mutation.keep())) {
            throw AdminErrors.unavailable();
        }
        mutations.markState(operation, AuthMutationState.COMPLETED);
        operations.markCompleted(operation);
    }

    @Transactional
    public void abort(String operation, Instant olderThan) {
        var initial = mutation(operation);
        lock(initial.owner());
        var mutation = mutation(operation);
        if (mutation.state() != AuthMutationState.PREPARED
                || (olderThan != null && !mutation.updatedAt().isBefore(olderThan))) {
            return;
        }
        sessions.abort(mutation.owner(), operation, mutation.previous());
        mutations.markState(operation, AuthMutationState.ABORTED);
    }

    AdminAccount lock(long id) {
        var row = accounts.lockById(id);
        if (row == null) {
            throw AdminErrors.error(NOT_FOUND, "Administrator not found");
        }
        return AdminAccount.from(row);
    }

    Mutation mutation(String operation) {
        var row = mutations.selectById(operation);
        if (row == null) {
            throw AdminErrors.error(NOT_FOUND, "Administrator mutation not found");
        }
        return new Mutation(
                row.getSubjectId(),
                row.getState(),
                row.getBaseVersion(),
                row.getNextVersion(),
                row.getPreviousGuard(),
                row.getNextGuard(),
                row.getKeepDigest(),
                row.getUpdatedAt());
    }

    void lockAdministration() {
        locks.lockSingleton();
    }

    long countSuperAdmins() {
        return accounts.selectCount(
                Wrappers.lambdaQuery(AdminAccountDO.class).eq(AdminAccountDO::getRole, AdminRole.SUPER_ADMIN));
    }

    void ensureNoMutation(long id) {
        long active = mutations.selectCount(Wrappers.lambdaQuery(AuthMutationDO.class)
                .eq(AuthMutationDO::getSubjectId, id)
                .in(AuthMutationDO::getState, AuthMutationState.PREPARED, AuthMutationState.COMMITTED));
        if (active > 0) {
            throw AdminErrors.unavailable();
        }
    }

    AdminSessions.Session authorize(String digest, boolean superAdmin, boolean allowPasswordChange) {
        var actor = sessions.requireDigest(digest);
        if (!allowPasswordChange && actor.mustChangePassword()) {
            throw AdminErrors.error(PASSWORD_CHANGE_REQUIRED, "Change your password before continuing");
        }
        if (superAdmin && actor.role() != AdminRole.SUPER_ADMIN) {
            throw AdminErrors.error(ADMIN_ROLE_REQUIRED, "Super administrator role required");
        }
        return actor;
    }

    private AdminAccount insert(String username, String hash, AdminRole role) {
        long id = ids.nextId();
        var row = new AdminAccountDO();
        row.setId(id);
        row.setUsername(username);
        row.setPasswordHash(hash);
        row.setRole(role);
        try {
            accounts.insertAccount(row);
        } catch (DuplicateKeyException duplicate) {
            throw AdminErrors.invalid("Administrator username is already in use");
        }
        return find(id);
    }

    private AdminAccount find(long id) {
        var row = accounts.selectById(id);
        if (row == null) {
            throw AdminErrors.error(NOT_FOUND, "Administrator not found");
        }
        return AdminAccount.from(row);
    }

    record Mutation(
            long owner,
            AuthMutationState state,
            long base,
            long nextVersion,
            String previous,
            String next,
            String keep,
            Instant updatedAt) {}
}
