package com.duofolk.user.account;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.duofolk.user.account.entity.HumanAccountDO;
import com.duofolk.user.account.entity.UserDO;
import com.duofolk.user.account.mapper.HumanAccountMapper;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.account.model.UserType;
import com.duofolk.user.auth.entity.AuthMutationDO;
import com.duofolk.user.auth.mapper.AuthMutationMapper;
import com.duofolk.user.auth.model.AuthMutationState;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

@Repository
public class MybatisUserAccountRepository implements UserAccountRepository {
    private final UserMapper users;
    private final HumanAccountMapper humans;
    private final AuthMutationMapper mutations;

    public MybatisUserAccountRepository(UserMapper users, HumanAccountMapper humans, AuthMutationMapper mutations) {
        this.users = users;
        this.humans = humans;
        this.mutations = mutations;
    }

    @Override
    public boolean existsByEmail(String email) {
        return humans.countByEmail(email) > 0;
    }

    @Override
    public Optional<UserAccount> findByEmail(String email) {
        return Optional.ofNullable(users.accountByEmail(email)).map(UserAccount::from);
    }

    @Override
    public Optional<UserAccount> findById(long id) {
        return Optional.ofNullable(users.accountById(id)).map(UserAccount::from);
    }

    @Override
    public Optional<UserAccount> lockById(long id) {
        return Optional.ofNullable(users.lockAccountById(id)).map(UserAccount::from);
    }

    @Override
    public Optional<UserAccount> lockAmong(long id, Collection<Long> others) {
        var locked = new TreeSet<>(others);
        locked.add(id);
        users.lockIds(List.copyOf(locked));
        // The first plain read of the transaction comes after the locks, so it sees what the lock holders committed.
        return findById(id);
    }

    @Override
    public Optional<LockedAccount> lockByEmail(String email) {
        var row = users.lockAccountByEmail(email);
        return row == null
                ? Optional.empty()
                : Optional.of(new LockedAccount(UserAccount.from(row), row.isPendingAuth()));
    }

    @Override
    public boolean hasPendingAuthentication(long id) {
        return mutations.selectCount(Wrappers.lambdaQuery(AuthMutationDO.class)
                        .eq(AuthMutationDO::getSubjectId, id)
                        .in(AuthMutationDO::getState, AuthMutationState.PREPARED, AuthMutationState.COMMITTED))
                > 0;
    }

    @Override
    public void insert(UserAccount account) {
        var user = new UserDO();
        user.setId(account.id());
        user.setType(UserType.HUMAN);
        user.setNickname(account.nickname());
        user.setBio(account.bio());
        user.setLanguage(account.language());
        user.setStatus(account.status());
        user.setStatusVersion(account.statusVersion());
        users.insertHumanUser(user);
        var human = new HumanAccountDO();
        human.setId(account.id());
        human.setEmail(account.email());
        human.setPasswordHash(account.passwordHash());
        humans.insertAccount(human);
    }
}
