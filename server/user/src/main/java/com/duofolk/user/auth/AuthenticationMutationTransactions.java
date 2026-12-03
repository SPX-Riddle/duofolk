package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserAccountRepository;
import com.duofolk.user.account.mapper.HumanAccountMapper;
import com.duofolk.user.auth.entity.AuthMutationDO;
import com.duofolk.user.auth.mapper.AuthMutationMapper;
import com.duofolk.user.auth.model.AuthMutationState;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

@Service
public class AuthenticationMutationTransactions {
    private final AuthMutationMapper mutations;
    private final UserAccountRepository accounts;
    private final HumanAccountMapper humans;
    private final RedisSessionStore sessions;

    public AuthenticationMutationTransactions(
            AuthMutationMapper mutations,
            UserAccountRepository accounts,
            HumanAccountMapper humans,
            RedisSessionStore sessions) {
        this.mutations = mutations;
        this.accounts = accounts;
        this.humans = humans;
        this.sessions = sessions;
    }

    @Transactional
    public void prepare(long userId, String operationId, String keepDigest) {
        var account = lock(userId);
        var existing = find(operationId);
        if (existing.isPresent()) {
            if (existing.get().subjectId() != userId
                    || !Objects.equals(existing.get().keepDigest(), keepDigest)) {
                throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Authentication operation conflict");
            }
            return;
        }
        if (accounts.hasPendingAuthentication(userId)) {
            throw RedisSessionStore.unavailable();
        }
        String previous = Objects.toString(sessions.guard(Long.toString(userId)), "");
        if (!previous.isEmpty() && !previous.startsWith("active:" + account.authVersion() + ":")) {
            throw RedisSessionStore.unavailable();
        }
        if (keepDigest != null) {
            var kept = sessions.getByDigest(Long.toString(userId), keepDigest)
                    .orElseThrow(() -> new ApiException(ErrorCode.AUTH_REQUIRED, "Session has expired"));
            if (!kept.userId().equals(Long.toString(userId))) {
                throw new ApiException(ErrorCode.FORBIDDEN, "Session belongs to another account");
            }
        }
        long version = Math.addExact(account.authVersion(), 1);
        var mutation = new AuthMutationDO();
        mutation.setMutationId(operationId);
        mutation.setSubjectId(userId);
        mutation.setOperation("revokeSessions");
        mutation.setStateVersion(version);
        mutation.setBaseVersion(account.authVersion());
        mutation.setPreviousGuard(previous);
        mutation.setNextGuard(RedisSessionStore.newGuard(version));
        mutation.setKeepSessionDigest(keepDigest);
        mutations.insertPrepared(mutation);
    }

    @Transactional
    public void commit(
            long userId, String operationId, Collection<Long> alsoLocked, Consumer<UserAccount> businessChange) {
        var account = alsoLocked.isEmpty()
                ? lock(userId)
                : accounts.lockAmong(userId, alsoLocked)
                        .orElseThrow(() -> new ApiException(ErrorCode.AUTH_REQUIRED, "Account does not exist"));
        var mutation = require(operationId, userId);
        if (Set.of(AuthMutationState.COMMITTED, AuthMutationState.COMPLETED, AuthMutationState.SUPERSEDED)
                .contains(mutation.state())) {
            return;
        }
        if (mutation.state() != AuthMutationState.PREPARED || account.authVersion() != mutation.baseVersion()) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Authentication operation is no longer applicable");
        }
        if (!sessions.block(Long.toString(userId), operationId, mutation.previousGuard())) {
            throw RedisSessionStore.unavailable();
        }
        businessChange.accept(account);
        humans.bumpAuthVersion(userId, mutation.version());
        mutations.markState(operationId, AuthMutationState.COMMITTED);
    }

    @Transactional
    public void finish(long userId, String operationId) {
        var account = lock(userId);
        var mutation = require(operationId, userId);
        if (mutation.state() != AuthMutationState.COMMITTED) {
            return;
        }
        if (account.authVersion() > mutation.version()) {
            mutations.markState(operationId, AuthMutationState.SUPERSEDED);
            return;
        }
        if (account.authVersion() != mutation.version()
                || !sessions.finish(
                        Long.toString(userId),
                        operationId,
                        mutation.previousGuard(),
                        mutation.nextGuard(),
                        mutation.version(),
                        mutation.keepDigest())) {
            throw RedisSessionStore.unavailable();
        }
        mutations.markState(operationId, AuthMutationState.COMPLETED);
    }

    @Transactional
    public void abortPrepared(long userId, String operationId, Instant now) {
        var account = lock(userId);
        var mutation = require(operationId, userId);
        if (mutation.state() != AuthMutationState.PREPARED
                || !mutation.updatedAt().isBefore(now.minusSeconds(30))) {
            return;
        }
        if (account.authVersion() != mutation.baseVersion()) {
            throw RedisSessionStore.unavailable();
        }
        sessions.rollback(Long.toString(userId), operationId, mutation.previousGuard());
        mutations.markState(operationId, AuthMutationState.ABORTED);
    }

    public List<AuthMutationDO> recoverable(Instant cutoff) {
        return mutations.findRecoverable(cutoff);
    }

    private UserAccount lock(long userId) {
        return accounts.lockById(userId)
                .orElseThrow(() -> new ApiException(ErrorCode.AUTH_REQUIRED, "Account does not exist"));
    }

    private Mutation require(String operationId, long userId) {
        return find(operationId)
                .filter(value -> value.subjectId() == userId)
                .orElseThrow(() -> new ApiException(ErrorCode.INVALID_ARGUMENT, "Unknown authentication operation"));
    }

    private Optional<Mutation> find(String operationId) {
        return Optional.ofNullable(mutations.selectById(operationId)).map(AuthenticationMutationTransactions::mutation);
    }

    private static Mutation mutation(AuthMutationDO row) {
        return new Mutation(
                row.getMutationId(),
                row.getSubjectId(),
                row.getState(),
                row.getBaseVersion(),
                row.getStateVersion(),
                row.getPreviousGuard(),
                row.getNextGuard(),
                row.getKeepSessionDigest(),
                row.getUpdatedAt());
    }

    private record Mutation(
            String id,
            long subjectId,
            AuthMutationState state,
            long baseVersion,
            long version,
            String previousGuard,
            String nextGuard,
            String keepDigest,
            Instant updatedAt) {}
}
