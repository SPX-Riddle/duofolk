package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.user.TestRateLimits;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.account.dto.ManagementCommand;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.agent.AgentDirectory;
import com.duofolk.user.auth.AgentCredentialCache;
import com.duofolk.user.auth.AuthenticationMutations;
import com.duofolk.user.auth.RandomCredentials;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.events.AccountEventReceipts;
import com.duofolk.user.events.EventCaches;
import com.duofolk.user.events.UserEvents;
import com.duofolk.user.events.dto.EventReceiptRequest;
import com.duofolk.user.friend.FriendDirectory;
import com.duofolk.user.search.SearchIndex;
import com.duofolk.user.search.UserSearch;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the management operations of the user service send (09 sections 8 and 12): MySQL statements, including the
 * transaction manager's, Valkey commands and Valkey round trips, and calls to Elasticsearch, counted as HTTP. Each
 * operation that touches several objects runs with two numbers of them and must cost the same.
 *
 * <p>The account events fence every cache they change, wired as in the application, so the counts include the
 * markers written before each commit.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ManagementAccessIT {
    /** 09 section 8.2, avatar upload: MySQL statements and Valkey round trips, besides the one object write. */
    static final int AVATAR_UPLOAD_BUDGET = 7;

    private static final String AGENT_USER = "INSERT INTO `user`(id,type,status,nickname,created_at,updated_at) "
            + "VALUES (?,'agent','active','Agent',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))";
    private static final String AGENT = "INSERT INTO agent(id,owner_id,runtime_kind,created_at,updated_at) "
            + "VALUES (?,?,'codex',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))";
    private static final String CREDENTIAL = "INSERT INTO agent_credential(agent_id,token_plaintext,token_digest,"
            + "created_at) VALUES (?,?,UNHEX(?),UTC_TIMESTAMP(3))";

    MySQLContainer<?> mysql;
    GenericContainer<?> valkey;
    TestRedis redis;
    JdbcTemplate jdbc;
    UserTestSupport db;
    DataSourceTransactionManager manager;
    AccessCounter counter;
    ManagementWrites writes;
    AccountLifecycle lifecycle;
    AccountEventReceipts receipts;
    ManagementQueries queries;
    AvatarService avatars;
    final FakeStorage storage = new FakeStorage();
    UserSearch search;
    final FakeSearch index = new FakeSearch();
    /** Valkey round trips: every command and every batch of commands goes through one template callback. */
    final AtomicLong roundTrips = new AtomicLong();

    final AtomicLong ids = new AtomicLong(5_000_000);

    /** What one operation sent; {@code valkeyCalls} are round trips, {@code counts.valkey()} commands. */
    record Used(AccessCounter.Counts counts, long valkeyCalls) {
        long mysql() {
            return counts.mysql();
        }

        @Override
        public String toString() {
            return "MySQL " + counts.mysql() + ", Valkey " + valkeyCalls + " round trips (" + counts.valkey()
                    + " commands), HTTP " + counts.http();
        }
    }

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql().withDatabaseName("management");
        valkey = IntegrationContainers.valkey();
        mysql.start();
        valkey.start();
        TestSchema.apply(mysql, "user");
        // One reused connection keeps connection setup out of the counts, as a pooled connection does.
        var source = new SingleConnectionDataSource(
                mysql.getJdbcUrl() + "?useLocalSessionState=true", mysql.getUsername(), mysql.getPassword(), true);
        jdbc = new JdbcTemplate(source);
        db = new UserTestSupport(jdbc);
        manager = new DataSourceTransactionManager(source);
        redis = TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379));
        var counted = new StringRedisTemplate(redis.factory()) {
            @Override
            public <T> T execute(RedisCallback<T> action, boolean exposeConnection, boolean pipeline) {
                roundTrips.incrementAndGet();
                return super.execute(action, exposeConnection, pipeline);
            }
        };
        var scripts = new ScriptedRedis(counted, RedisSessionStore::unavailable);
        var cache = new VersionedCache(scripts);
        var friends = new FriendDirectory(db.users, db.friends, scripts);
        var events = EventCaches.fencing(
                new UserEvents(db.tasks(manager, JacksonDefaults.mapper()), 0, "user-events"),
                cache,
                new AccountProfileCache(cache, db.users),
                new AgentCredentialCache(cache, db.credentials),
                new AgentDirectory(db.agents, cache),
                friends);
        AuthenticationMutations mutations =
                db.authenticationMutations(manager, db.accounts(), new RedisSessionStore(scripts, Duration.ofDays(30)));
        writes = db.managementWrites(
                manager, db.administration(manager, mutations, events), db.invites(manager, "invite"));
        lifecycle = db.accountLifecycle(manager, events, mutations, db.accounts(), NoOpPasswordEncoder.getInstance());
        lifecycle.setFriendDirectory(friends);
        receipts = new AccountEventReceipts(db.operations);
        queries = new ManagementQueries(db.users, index);
        var directory = new UserDirectory(
                db.users, db.humans, "https://example.org", "", new AccountProfileCache(cache, db.users), cache);
        search = db.userSearch(manager, index, directory, TestRateLimits.of(scripts));
        avatars = db.avatars(manager, directory, events, storage);
        counter = new AccessCounter().count(mysql).count(redis);
    }

    @AfterAll
    void close() {
        if (counter != null) {
            counter.close();
        }
        if (redis != null) {
            redis.close();
        }
        if (valkey != null) {
            valkey.stop();
        }
        if (mysql != null) {
            mysql.stop();
        }
    }

    Used during(AccessCounter.Action action) throws Exception {
        long before = roundTrips.get();
        var counts = counter.during(action);
        return new Used(counts, roundTrips.get() - before);
    }

    /**
     * A human's deactivation also deactivates every Agent: their statuses, user rows, cleanup operations, events and
     * cache markers. With one Agent and with three it costs the same, and so does chat's receipt for one cleanup.
     */
    @Test
    void deactivatingAnOwnerCostsTheSameWithOneOrThreeAgents() throws Exception {
        long warm = human();
        agents(warm, 1);
        lifecycle.deactivateHuman(warm, "test");
        long one = human();
        agents(one, 1);
        long three = human();
        var owned = agents(three, 3);
        var deactivateOne = during(() -> lifecycle.deactivateHuman(one, "test"));
        var deactivateThree = during(() -> lifecycle.deactivateHuman(three, "test"));
        same("deactivate owner (Agents)", 1, deactivateOne, 3, deactivateThree);
        for (long agent : owned) {
            assertEquals(
                    "deactivated pending deactivated pending",
                    jdbc.queryForObject(
                            "SELECT CONCAT(a.status,' ',a.cleanup_status,' ',u.status,' ',o.status) FROM agent a "
                                    + "JOIN `user` u ON u.id = a.id AND u.status_version = a.status_version "
                                    + "JOIN agent_operation o ON o.operation_id = a.cleanup_operation_id "
                                    + "AND o.status_version = a.status_version WHERE a.id=?",
                            String.class,
                            agent));
        }
        assertEquals(3, agentEvents(owned, "deactivated"));
        var receipt = cleanupReceipt(owned.getFirst());
        var chat = (HttpServletRequest) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {HttpServletRequest.class},
                (proxy, method, args) -> method.getName().equals("getHeader") ? "chat" : null);
        var received = during(() -> receipts.receipt(receipt, chat));
        System.out.printf("ACCESS cleanup receipt 1: %s%n", received);
        assertEquals(2, received.mysql(), "one read and one update, without a transaction");
        assertEquals(
                "completed completed",
                jdbc.queryForObject(
                        "SELECT CONCAT(a.cleanup_status,' ',o.status) FROM agent a JOIN agent_operation o "
                                + "ON o.operation_id = a.cleanup_operation_id WHERE a.id=?",
                        String.class,
                        owned.getFirst()));
        assertEquals(
                2,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM agent WHERE id IN (?,?) AND cleanup_status='pending'",
                        Integer.class,
                        owned.get(1),
                        owned.get(2)),
                "a receipt completes only its own Agent");
    }

    private EventReceiptRequest cleanupReceipt(long agent) {
        var event = jdbc.queryForMap(
                "SELECT t.task_id, e.event_id FROM business_task t JOIN outbox_event e ON e.event_id = t.event_id "
                        + "WHERE e.event_type='AgentStatusChanged' AND e.aggregate_id=? "
                        + "AND JSON_UNQUOTE(JSON_EXTRACT(e.payload,'$.data.status'))='deactivated'",
                Long.toString(agent));
        return new EventReceiptRequest(
                event.get("task_id").toString(), event.get("event_id").toString(), 0);
    }

    /**
     * Changing an avatar writes the account's own new file outside any transaction, then locks and updates the
     * account in one short transaction with its cache markers; the previous file is deleted after commit, off the
     * request.
     */
    @Test
    void changingAnAvatarIsOneObjectWriteAndOneShortTransaction() throws Exception {
        long user = human();
        avatars.upload(user, png(0));
        String previous = avatarKey(user);
        int events = jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class);
        var upload = during(() -> avatars.upload(user, png(1)));
        System.out.printf("ACCESS avatar upload 1: %s%n", upload);
        assertEquals(1, upload.counts().http(), "one PUT, outside the transaction");
        assertTrue(
                upload.counts().mysql() + upload.valkeyCalls() <= AVATAR_UPLOAD_BUDGET,
                "09 section 8.2, avatar upload: " + upload);
        String current = avatarKey(user);
        assertTrue(current.startsWith(user + "-"), current);
        assertTrue(storage.objects.containsKey(current));
        awaitDeleted(previous);
        assertEquals(
                events,
                jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class),
                "no service is told of a new avatar");
    }

    /** A failed write leaves the account as it was; a rejected change deletes the file it had written. */
    @Test
    void aFailedAvatarChangeLeavesTheAccountAsItWas() throws Exception {
        long user = human();
        avatars.upload(user, png(20));
        String shown = avatarKey(user);
        storage.failPuts = true;
        assertThrows(ApiException.class, () -> avatars.upload(user, png(21)));
        storage.failPuts = false;
        assertEquals(shown, avatarKey(user));
        int files = storage.objects.size();
        assertThrows(ApiException.class, () -> avatars.upload(Long.MAX_VALUE, png(22)));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (storage.objects.size() > files && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(files, storage.objects.size(), "the file of a rejected change is deleted");
        assertTrue(storage.objects.containsKey(shown));
    }

    private void awaitDeleted(String key) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (storage.objects.containsKey(key) && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertFalse(storage.objects.containsKey(key), "the replaced file is deleted after commit");
    }

    private String avatarKey(long user) {
        return jdbc.queryForObject("SELECT avatar_key FROM `user` WHERE id=?", String.class, user);
    }

    /** A distinct PNG signature for each seed. */
    private static byte[] png(int seed) {
        var bytes = new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 0};
        bytes[8] = (byte) seed;
        bytes[9] = (byte) (seed >> 8);
        return bytes;
    }

    /** Object storage in memory; each request counts as one HTTP call. */
    final class FakeStorage implements AvatarStore {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        volatile boolean failPuts;

        @Override
        public void put(String key, byte[] bytes) {
            counter.http();
            if (failPuts) {
                throw new ApiException(ErrorCode.UNAVAILABLE, "Storage down");
            }
            objects.put(key, bytes.clone());
        }

        @Override
        public byte[] get(String key) {
            counter.http();
            return objects.get(key);
        }

        @Override
        public void delete(String key) {
            // Deletes run after commit on another thread and are not part of the request's accesses.
            objects.remove(key);
        }
    }

    /**
     * A ban reaches every active Agent of the owner: their statuses, user rows, events and cache markers, and the
     * owner's sessions. With one Agent and with three it costs the same; so does the unban that restores them.
     */
    @Test
    void banningAndUnbanningAnOwnerCostTheSameWithOneOrThreeAgents() throws Exception {
        long warm = human();
        agents(warm, 1);
        writes.execute(status("ban", warm));
        writes.execute(status("unban", warm));
        long one = human();
        agents(one, 1);
        long three = human();
        var owned = agents(three, 3);
        var banOne = during(() -> writes.execute(status("ban", one)));
        var banThree = during(() -> writes.execute(status("ban", three)));
        same("ban owner (Agents)", 1, banOne, 3, banThree);
        for (long agent : owned) {
            assertEquals(
                    "banned owner banned",
                    jdbc.queryForObject(
                            "SELECT CONCAT(a.status,' ',a.ban_source,' ',u.status) FROM agent a "
                                    + "JOIN `user` u ON u.id = a.id "
                                    + "WHERE a.id=? AND u.status_version = a.status_version",
                            String.class,
                            agent));
        }
        assertEquals(3, agentEvents(owned, "banned"));
        var unbanOne = during(() -> writes.execute(status("unban", one)));
        var unbanThree = during(() -> writes.execute(status("unban", three)));
        same("unban owner (Agents)", 1, unbanOne, 3, unbanThree);
        for (long agent : owned) {
            assertEquals(
                    "active active",
                    jdbc.queryForObject(
                            "SELECT CONCAT(a.status,' ',u.status) FROM agent a JOIN `user` u ON u.id = a.id "
                                    + "WHERE a.id=? AND a.ban_source IS NULL AND u.status_version = a.status_version",
                            String.class,
                            agent));
        }
        assertEquals(3, agentEvents(owned, "active"));
        assertEquals(0, banThree.counts().http() + unbanThree.counts().http());
    }

    /** An Agent banned and restored on its own: one object, reported for the budget. */
    @Test
    void banningAndUnbanningOneAgent() throws Exception {
        long owner = human();
        var agents = agents(owner, 2);
        writes.execute(status("ban", agents.getFirst()));
        writes.execute(status("unban", agents.getFirst()));
        var ban = during(() -> writes.execute(status("ban", agents.getLast())));
        var unban = during(() -> writes.execute(status("unban", agents.getLast())));
        System.out.printf("ACCESS ban Agent 1: %s%nACCESS unban Agent 1: %s%n", ban, unban);
        assertEquals(0, ban.counts().http() + unban.counts().http());
    }

    @Test
    void generatingAndVoidingInvitationsCostTheSameForOneOrAHundredCodes() throws Exception {
        generate(1);
        var created = new String[2];
        var createOne = during(() -> created[0] = generate(1));
        var createHundred = during(() -> created[1] = generate(100));
        same("invite create (codes)", 1, createOne, 100, createHundred);
        assertEquals(
                List.of(1, 100),
                List.of(codes(created[0]).size(), codes(created[1]).size()));
        writes.execute(voiding(null, codes(generate(1))));
        var voidOne = during(() -> writes.execute(voiding(null, codes(created[0]))));
        var voidHundred = during(() -> writes.execute(voiding(null, codes(created[1]))));
        same("invite void codes (codes)", 1, voidOne, 100, voidHundred);
        assertEquals(101, revoked(created[0]) + revoked(created[1]));
        String one = generate(1);
        String hundred = generate(100);
        var batchOne = during(() -> writes.execute(voiding(one, null)));
        var batchHundred = during(() -> writes.execute(voiding(hundred, null)));
        same("invite void batch (codes)", 1, batchOne, 100, batchHundred);
        assertEquals(101, revoked(one) + revoked(hundred));
    }

    /** The administrator's user list, nickname search and detail, and the users' own search. */
    @Test
    void userQueriesCostTheSameForOneOrTwentyUsers() throws Exception {
        var users = new ArrayList<String>();
        for (int i = 0; i < 20; i++) {
            users.add(Long.toString(human()));
        }
        queries.users("", null, null, null, 20);
        var listOne = during(() -> queries.users("", null, null, null, 1));
        var listTwenty = during(() -> queries.users("", null, null, null, 20));
        same("admin user list (users)", 1, listOne, 20, listTwenty);
        index.hits = users.subList(0, 1);
        var nicknameOne = during(() -> queries.users("User", null, null, null, 20));
        index.hits = users;
        var nicknameTwenty = during(() -> queries.users("User", null, null, null, 20));
        same("admin nickname search (users)", 1, nicknameOne, 20, nicknameTwenty);
        assertEquals(20, ((List<?>) queries.users("User", null, null, null, 20).get("items")).size());
        long one = human();
        agents(one, 1);
        long three = human();
        agents(three, 3);
        var detailOne = during(() -> queries.detail(one, 0));
        var detailThree = during(() -> queries.detail(three, 0));
        same("admin user detail (Agents)", 1, detailOne, 3, detailThree);
        jdbc.update("UPDATE user_search_state SET ready = TRUE WHERE singleton_id = 1");
        index.hits = List.of();
        search.search(ids.incrementAndGet(), "User", null, 20);
        index.hits = users.subList(0, 1);
        var searchOne = during(() -> search.search(ids.incrementAndGet(), "User", null, 20));
        index.hits = users;
        var searchTwenty = during(() -> search.search(ids.incrementAndGet(), "User", null, 20));
        same("user search, profiles not cached (users)", 1, searchOne, 20, searchTwenty);
        var cachedTwenty = during(() -> search.search(ids.incrementAndGet(), "User", null, 20));
        System.out.printf("ACCESS user search, profiles cached 20: %s%n", cachedTwenty);
        assertEquals(
                20,
                search.search(ids.incrementAndGet(), "User", null, 20).items().size());
    }

    private String generate(int count) {
        String batch = UUID.randomUUID().toString();
        writes.execute(new ManagementCommand(batch, "inviteCreate", null, null, null, count, "Team", null, null));
        return batch;
    }

    private List<String> codes(String batch) {
        return jdbc.queryForList("SELECT code FROM invite_code WHERE batch_id=?", String.class, batch);
    }

    private int revoked(String batch) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM invite_code WHERE batch_id=? AND status='revoked'", Integer.class, batch);
    }

    private int agentEvents(List<Long> agents, String status) {
        int total = 0;
        for (long agent : agents) {
            total += jdbc.queryForObject(
                    "SELECT COUNT(*) FROM outbox_event WHERE event_type='AgentStatusChanged' AND aggregate_id=? "
                            + "AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.data.status'))=? "
                            + "AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.data.ownerId')) IS NOT NULL",
                    Integer.class,
                    Long.toString(agent),
                    status);
        }
        return total;
    }

    /** Asserts that an operation on few and on many objects costs the same and reports both. */
    static void same(String operation, int few, Used fewUsed, int many, Used manyUsed) {
        System.out.printf("ACCESS %s %d: %s%n", operation, few, fewUsed);
        System.out.printf("ACCESS %s %d: %s%n", operation, many, manyUsed);
        assertEquals(fewUsed.mysql(), manyUsed.mysql(), operation + " MySQL");
        assertEquals(fewUsed.valkeyCalls(), manyUsed.valkeyCalls(), operation + " Valkey round trips");
        assertEquals(fewUsed.counts().http(), manyUsed.counts().http(), operation + " HTTP");
    }

    long human() {
        long id = ids.incrementAndGet();
        var account =
                new UserAccount(id, "user" + id + "@example.org", "test", "User", "", "en", AccountStatus.ACTIVE, 1);
        new TransactionTemplate(manager)
                .executeWithoutResult(status -> db.accounts().insert(account));
        return id;
    }

    /** Agents of the owner, each with a credential, as onboarding leaves them. */
    List<Long> agents(long owner, int count) {
        var result = new ArrayList<Long>();
        for (int i = 0; i < count; i++) {
            long id = ids.incrementAndGet();
            jdbc.update(AGENT_USER, id);
            jdbc.update(AGENT, id, owner);
            String token = "token-" + id;
            jdbc.update(CREDENTIAL, id, token.getBytes(StandardCharsets.UTF_8), RandomCredentials.digest(token));
            result.add(id);
        }
        return result;
    }

    static ManagementCommand status(String action, long user) {
        return new ManagementCommand(
                UUID.randomUUID().toString(), action, Long.toString(user), "Reason", null, null, null, null, null);
    }

    static ManagementCommand voiding(String batch, List<String> codes) {
        return new ManagementCommand(
                UUID.randomUUID().toString(), "inviteVoid", null, null, null, null, null, batch, codes);
    }

    /** Elasticsearch replaced by fixed hits; each search counts as one HTTP call. */
    final class FakeSearch extends SearchIndex {
        List<String> hits = List.of();

        FakeSearch() {
            super(null, "");
        }

        @Override
        public boolean exists(String name) {
            counter.http();
            return true;
        }

        @Override
        public List<Hit> search(String name, String query, int size, List<Object> after) {
            counter.http();
            return hits.stream().map(id -> new Hit(id, List.of(1, id))).toList();
        }

        @Override
        public List<Hit> administrativeSearch(String query, String type, String status, int size, List<Object> after) {
            counter.http();
            return hits.stream().map(id -> new Hit(id, List.of(1, id))).toList();
        }
    }
}
