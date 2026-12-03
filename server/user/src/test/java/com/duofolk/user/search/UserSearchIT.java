package com.duofolk.user.search;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.search.SearchIndexes;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.user.TestRateLimits;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.account.ManagementQueries;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.account.UserDirectory;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.auth.RedisSessionStore;
import com.duofolk.user.events.UserEvents;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UserSearchIT {
    @Test
    void phraseSearchExactCodeStatusFilteringAndIndexRebuildUseAuthoritativeProfiles() {
        DockerRequirement.check();
        try (var mysql = IntegrationContainers.mysql().withDatabaseName("account_search");
                var redis = IntegrationContainers.valkey();
                var es = IntegrationContainers.elasticsearch()) {
            mysql.start();
            redis.start();
            var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            var jdbc = new JdbcTemplate(source);
            var manager = new DataSourceTransactionManager(source);
            var tx = new TransactionTemplate(manager);
            TestSchema.apply(source, "user");
            var db = new UserTestSupport(jdbc);
            var repository = db.accounts();
            tx.executeWithoutResult(s -> {
                repository.insert(new UserAccount(
                        42, "search1@example.org", "hash", "王小明", "", "zh-CN", AccountStatus.ACTIVE, 1));
                repository.insert(new UserAccount(
                        43, "search2@example.org", "hash", "小王明", "", "zh-CN", AccountStatus.ACTIVE, 1));
            });
            var indexes = new SearchIndexes(es.client());
            var index = new SearchIndex(indexes, es.prefix());
            try (var accountRedisConnection =
                    TestRedis.connect("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379))) {
                var accountRedis = new ScriptedRedis(accountRedisConnection.template(), RedisSessionStore::unavailable);
                var directory = new UserDirectory(db.users, db.humans, "https://example.org");
                var service = db.userSearch(manager, index, directory, TestRateLimits.of(accountRedis));
                assertTrue(service.search(42, "小明", null, 20).items().isEmpty());
                service.synchronize();
                assertEquals(
                        "42",
                        service.search(42, "小明", null, 20).items().getFirst().id());
                assertEquals(1, service.search(42, "小明", null, 20).items().size());
                assertEquals(
                        "43",
                        service.search(42, "43", null, 20).items().getFirst().id());
                var events = new UserEvents(
                        TestMybatis.reliableTasks(jdbc.getDataSource(), tx, JacksonDefaults.mapper()),
                        0,
                        "user-events");
                String event = tx.execute(s -> {
                    jdbc.update("UPDATE `user` SET nickname='新名字',profile_version=profile_version+1 WHERE id=42");
                    return events.emit("ProfileUpdated", "user", 42, 2, Map.of("userId", "42"));
                });
                assertTrue(service.consume(event));
                assertTrue(service.consume(event));
                index.refresh("duofolk-users-v1");
                assertEquals(
                        "42",
                        service.search(43, "新名字", null, 20).items().getFirst().id());
                jdbc.update("UPDATE `user` SET status='banned',status_version=status_version+1 WHERE id=42");
                assertTrue(
                        service.search(43, "新名字", null, 20).items().isEmpty(),
                        "A stale index must not disclose a banned profile");
                String users = es.prefix() + UserSearch.INDEX;
                assertTrue(indexes.exists(users));
                indexes.deleteIndex(users);
                assertTrue(service.search(43, "小王明", null, 20).items().isEmpty());
                service.synchronize();
                assertEquals(
                        "43",
                        service.search(43, "小王明", null, 20).items().getFirst().id());
                var management = new ManagementQueries(db.users, index);
                assertEquals("banned", management.user(42).status());
                assertEquals(
                        1,
                        ((List<?>) management
                                        .users("新名字", "human", "banned", null, 20)
                                        .get("items"))
                                .size());
                assertEquals(
                        1,
                        ((List<?>) management
                                        .users("search1@example.org", null, null, null, 20)
                                        .get("items"))
                                .size());
                assertEquals(
                        0,
                        ((List<?>) management
                                        .users("123456789", null, null, null, 20)
                                        .get("items"))
                                .size());
                assertEquals(
                        1,
                        ((List<?>) management.users("42", null, null, null, 20).get("items")).size());
                var page = management.users("", null, null, null, 1);
                assertNotNull(page.get("nextCursor"));
                assertThrows(
                        ApiException.class,
                        () -> management.users("43", null, null, (String) page.get("nextCursor"), 1));
                // In one bulk request, a write older than the stored version and the deletion of a missing
                // document are not failures, and the older write changes nothing.
                index.writeAll(List.of(
                        new SearchIndex.Write(
                                UserSearch.ADMIN_INDEX,
                                "43",
                                0,
                                Map.of("id", "43", "nickname", "旧名字", "type", "human", "status", "active")),
                        new SearchIndex.Write(UserSearch.INDEX, "999", 1, null)));
                index.refresh(UserSearch.ADMIN_INDEX);
                assertTrue(
                        ((List<?>) management.users("旧名字", null, null, null, 20).get("items")).isEmpty());
            }
        }
    }
}
