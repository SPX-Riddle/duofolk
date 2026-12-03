package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestSchema;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.api.AuthenticationRequest;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InternalAuthenticationIT {
    @Test
    void agentAndOwnerChangesTakeEffectOnTheNextCheckAndDatabaseFailureIsRetryable() {
        DockerRequirement.check();
        try (var mysql = IntegrationContainers.mysql().withDatabaseName("auth_test")) {
            mysql.start();
            var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            var jdbc = new JdbcTemplate(source);
            TestSchema.apply(source, "user");
            jdbc.update("INSERT INTO `user`(id,type,status,nickname,created_at,updated_at) "
                    + "VALUES (21,'human','active','Owner',UTC_TIMESTAMP(),UTC_TIMESTAMP())"
                    + ",(42,'agent','active','Agent',UTC_TIMESTAMP(),UTC_TIMESTAMP())");
            jdbc.update("""
                INSERT INTO human_account(id,email,password_hash,created_at,updated_at)
                VALUES (21,'owner@example.org','unused',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """);
            jdbc.update("""
                INSERT INTO agent(id,owner_id,runtime_kind,created_at,updated_at)
                VALUES (42,21,'codex',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """);
            byte[] digest = RandomCredentials.sha256("dfa_42_test");
            jdbc.update(
                    "INSERT INTO agent_credential VALUES (42,?,?,UTC_TIMESTAMP())", "dfa_42_test".getBytes(), digest);
            var sessions = new SessionService(new InMemorySessionStore(), Duration.ofDays(30));
            var db = new UserTestSupport(jdbc);
            var controller =
                    new InternalAuthenticationController(new CredentialAuthentication(sessions, db.credentials, null));
            var request = new AuthenticationRequest("agentToken", "dfa_42_test");
            var first = controller.authenticate(request).data();
            assertEquals("42", first.subjectId());
            assertEquals(HexFormat.of().formatHex(digest), first.credentialId());
            jdbc.update("UPDATE agent SET status='deactivated', status_version=2 WHERE id=42");
            assertEquals(
                    "USER_DEACTIVATED",
                    assertThrows(ApiException.class, () -> controller.authenticate(request))
                            .error()
                            .name());
            jdbc.update("UPDATE agent SET status='active', status_version=3 WHERE id=42");
            assertEquals(3, controller.authenticate(request).data().statusVersion());
            jdbc.update("UPDATE `user` SET status='banned' WHERE id=21");
            assertEquals(
                    "ACCOUNT_BANNED",
                    assertThrows(ApiException.class, () -> controller.authenticate(request))
                            .error()
                            .name());
            jdbc.update("UPDATE `user` SET status='active' WHERE id=21");
            assertEquals(
                    "CREDENTIAL_INVALID",
                    assertThrows(
                                    ApiException.class,
                                    () -> controller.authenticate(
                                            new AuthenticationRequest("agentToken", "dfa_unknown")))
                            .error()
                            .name());
            // A known secret under another Agent ID prefix is a different token.
            assertEquals(
                    "CREDENTIAL_INVALID",
                    assertThrows(
                                    ApiException.class,
                                    () -> controller.authenticate(
                                            new AuthenticationRequest("agentToken", "dfa_43_test")))
                            .error()
                            .name());
            var session = sessions.create("21", Instant.now());
            var humanRequest = new AuthenticationRequest("humanSession", session.sessionId());
            assertEquals("human", controller.authenticate(humanRequest).data().subjectType());
            sessions.revoke(session.sessionId());
            assertEquals(
                    "AUTH_REQUIRED",
                    assertThrows(ApiException.class, () -> controller.authenticate(humanRequest))
                            .error()
                            .name());
            // The same public auth error mapping is used for an unreachable writer and a failed query.
            jdbc.execute("DROP TABLE agent_credential");
            assertEquals(
                    "AUTH_SERVICE_UNAVAILABLE",
                    assertThrows(ApiException.class, () -> controller.authenticate(request))
                            .error()
                            .name());
        }
    }
}
