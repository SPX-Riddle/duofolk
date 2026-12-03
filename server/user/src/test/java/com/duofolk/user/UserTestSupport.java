package com.duofolk.user;

import com.duofolk.common.data.IdGenerator;
import com.duofolk.common.mq.ReliableTasks;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.account.AccountAdministration;
import com.duofolk.user.account.AccountAdministrationTransactions;
import com.duofolk.user.account.AccountLifecycle;
import com.duofolk.user.account.AccountLifecycleTransactions;
import com.duofolk.user.account.AvatarFiles;
import com.duofolk.user.account.AvatarService;
import com.duofolk.user.account.AvatarStore;
import com.duofolk.user.account.AvatarTransactions;
import com.duofolk.user.account.InviteService;
import com.duofolk.user.account.InviteTransactions;
import com.duofolk.user.account.ManagementWriteTransactions;
import com.duofolk.user.account.ManagementWrites;
import com.duofolk.user.account.MybatisUserAccountRepository;
import com.duofolk.user.account.UserAccountRepository;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.account.UserIdGenerator;
import com.duofolk.user.account.UserIdSequenceTransactions;
import com.duofolk.user.account.mapper.AccountAdminOperationMapper;
import com.duofolk.user.account.mapper.HumanAccountMapper;
import com.duofolk.user.account.mapper.InviteBatchMapper;
import com.duofolk.user.account.mapper.InviteCodeMapper;
import com.duofolk.user.account.mapper.UserIdSequenceMapper;
import com.duofolk.user.account.mapper.UserManagementReceiptMapper;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.agent.AgentService;
import com.duofolk.user.agent.AgentTransactions;
import com.duofolk.user.agent.mapper.AgentCredentialMapper;
import com.duofolk.user.agent.mapper.AgentMapper;
import com.duofolk.user.agent.mapper.AgentOperationMapper;
import com.duofolk.user.agent.mapper.OnboardingCodeMapper;
import com.duofolk.user.auth.AuthRateLimits;
import com.duofolk.user.auth.AuthenticationMutationTransactions;
import com.duofolk.user.auth.AuthenticationMutations;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.auth.mapper.AuthMutationMapper;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.friend.FriendDirectory;
import com.duofolk.user.friend.FriendService;
import com.duofolk.user.friend.FriendTransactions;
import com.duofolk.user.friend.mapper.FriendMapper;
import com.duofolk.user.friend.mapper.FriendRequestMapper;
import com.duofolk.user.search.SearchIndex;
import com.duofolk.user.search.UserSearch;
import com.duofolk.user.search.UserSearchTransactions;
import com.duofolk.user.search.mapper.OutboxEventMapper;
import com.duofolk.user.search.mapper.UserSearchReceiptMapper;
import com.duofolk.user.search.mapper.UserSearchStateMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Mapper bundle for tests that build services without a Spring context. */
public final class UserTestSupport {
    private final JdbcTemplate jdbc;
    public final UserMapper users;
    public final HumanAccountMapper humans;
    public final AgentMapper agents;
    public final AgentCredentialMapper credentials;
    public final OnboardingCodeMapper onboarding;
    public final AgentOperationMapper operations;
    public final FriendMapper friends;
    public final FriendRequestMapper requests;
    public final InviteBatchMapper batches;
    public final InviteCodeMapper codes;
    public final AccountAdminOperationMapper accountReceipts;
    public final UserManagementReceiptMapper receipts;
    public final AuthMutationMapper mutations;
    /** Avatar files of tests that do not look at object storage; deleting one does nothing. */
    public final AvatarFiles avatars = new AvatarFiles(new AvatarStore() {
        @Override
        public void put(String key, byte[] bytes) {}

        @Override
        public byte[] get(String key) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void delete(String key) {}
    });

    public final UserSearchStateMapper searchStates;
    public final UserSearchReceiptMapper searchReceipts;
    public final OutboxEventMapper outbox;
    public final UserIdSequenceMapper sequences;

    public UserTestSupport(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        var template = TestMybatis.template(jdbc.getDataSource(), "classpath*:mapper/**/*.xml");
        users = template.getMapper(UserMapper.class);
        humans = template.getMapper(HumanAccountMapper.class);
        agents = template.getMapper(AgentMapper.class);
        credentials = template.getMapper(AgentCredentialMapper.class);
        onboarding = template.getMapper(OnboardingCodeMapper.class);
        operations = template.getMapper(AgentOperationMapper.class);
        friends = template.getMapper(FriendMapper.class);
        requests = template.getMapper(FriendRequestMapper.class);
        batches = template.getMapper(InviteBatchMapper.class);
        codes = template.getMapper(InviteCodeMapper.class);
        accountReceipts = template.getMapper(AccountAdminOperationMapper.class);
        receipts = template.getMapper(UserManagementReceiptMapper.class);
        mutations = template.getMapper(AuthMutationMapper.class);
        searchStates = template.getMapper(UserSearchStateMapper.class);
        searchReceipts = template.getMapper(UserSearchReceiptMapper.class);
        outbox = template.getMapper(OutboxEventMapper.class);
        sequences = template.getMapper(UserIdSequenceMapper.class);
    }

    public MybatisUserAccountRepository accounts() {
        return new MybatisUserAccountRepository(users, humans, mutations);
    }

    public ReliableTasks tasks(PlatformTransactionManager manager, JsonMapper json) {
        return TestMybatis.reliableTasks(jdbc.getDataSource(), new TransactionTemplate(manager), json);
    }

    public InviteService invites(PlatformTransactionManager manager, String mode) {
        var transactional = TestMybatis.transactional(new InviteTransactions(batches, codes), manager);
        return new InviteService(codes, transactional, mode);
    }

    public ManagementWrites managementWrites(
            PlatformTransactionManager manager, AccountAdministration accounts, InviteService invites) {
        var transactional = TestMybatis.transactional(new ManagementWriteTransactions(receipts), manager);
        return new ManagementWrites(receipts, accountReceipts, batches, codes, transactional, accounts, invites);
    }

    public UserSearch userSearch(
            PlatformTransactionManager manager, SearchIndex index, UserDirectory directory, AuthRateLimits rates) {
        var transactional = TestMybatis.transactional(
                new UserSearchTransactions(users, searchStates, searchReceipts, outbox, index), manager);
        return new UserSearch(searchStates, transactional, index, directory, rates);
    }

    public UserIdGenerator userIds(PlatformTransactionManager manager) {
        var transactional = TestMybatis.transactional(new UserIdSequenceTransactions(sequences), manager);
        return UserIdGenerator.segmented(transactional, 100);
    }

    public AccountAdministration administration(
            PlatformTransactionManager manager, AuthenticationMutations mutations, UserEvents events) {
        var transactional = TestMybatis.transactional(new AccountAdministrationTransactions(users, agents), manager);
        return new AccountAdministration(users, humans, agents, accountReceipts, transactional, mutations, events);
    }

    public AvatarService avatars(
            PlatformTransactionManager manager, UserDirectory directory, UserEvents events, AvatarStore storage) {
        var files = new AvatarFiles(storage);
        var transactional = TestMybatis.transactional(new AvatarTransactions(users, directory, events, files), manager);
        return new AvatarService(transactional, storage, files);
    }

    public FriendService friendService(
            PlatformTransactionManager manager,
            AccountAccess access,
            UserDirectory directory,
            UserEvents events,
            IdGenerator ids,
            AuthRateLimits rates,
            FriendDirectory friendDirectory) {
        var transactional = TestMybatis.transactional(
                new FriendTransactions(users, friends, requests, agents, access, events, ids, friendDirectory),
                manager);
        return new FriendService(friends, requests, transactional, directory, rates);
    }

    public AccountLifecycle accountLifecycle(
            PlatformTransactionManager manager,
            UserEvents events,
            AuthenticationMutations mutations,
            MybatisUserAccountRepository repository,
            PasswordEncoder passwords) {
        var transactional = TestMybatis.transactional(
                new AccountLifecycleTransactions(users, agents, operations, onboarding, events), manager);
        return new AccountLifecycle(
                users,
                humans,
                agents,
                operations,
                onboarding,
                friends,
                requests,
                avatars,
                transactional,
                events,
                mutations,
                repository,
                passwords);
    }

    public AgentService agentService(
            PlatformTransactionManager manager,
            UserEvents events,
            UserIdGenerator userIds,
            String publicUrl,
            String basePath,
            int defaultAgentLimit) {
        var transactional = TestMybatis.transactional(
                new AgentTransactions(
                        users, agents, credentials, onboarding, friends, userIds, events, defaultAgentLimit),
                manager);
        return new AgentService(agents, onboarding, transactional, publicUrl, basePath, defaultAgentLimit);
    }

    public AuthenticationMutations authenticationMutations(
            PlatformTransactionManager manager, UserAccountRepository accounts, RedisSessionStore store) {
        var transactional = TestMybatis.transactional(
                new AuthenticationMutationTransactions(mutations, accounts, humans, store), manager);
        return new AuthenticationMutations(transactional);
    }
}
