package com.duofolk.chat.delivery;

import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestSchema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Storage contracts of the conversation-owned turn queue. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeliverySchemaIT {
    private static final Instant SENT = Instant.parse("2026-11-03T08:00:00Z");
    private static final List<String> TABLES = List.of("agent_turn", "agent_context_version", "agent_context");

    private MySQLContainer<?> mysql;
    private JdbcTemplate jdbc;

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql().withDatabaseName("chat_delivery_schema");
        mysql.start();
        var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        jdbc = new JdbcTemplate(source);
        TestSchema.apply(source, "chat");
    }

    @BeforeEach
    void reset() {
        for (String table : TABLES) {
            jdbc.execute("TRUNCATE TABLE " + table);
        }
    }

    @AfterAll
    void close() {
        if (mysql != null) {
            mysql.stop();
        }
    }

    @Test
    void agentOwnedDeliveryTablesAreGone() {
        for (String table : List.of(
                "agent_delivery",
                "agent_delivery_item",
                "agent_delivery_source",
                "delivery_inbox",
                "delivery_tombstone",
                "delivery_attempt",
                "turn_task")) {
            assertEquals(0, jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?
                """, Integer.class, table), table);
        }
        // There is no cross-owner FK requiring a conversation row to commit on this shard.
        assertEquals(0, jdbc.queryForObject("""
            SELECT COUNT(*) FROM information_schema.REFERENTIAL_CONSTRAINTS WHERE CONSTRAINT_SCHEMA=DATABASE()
            """, Integer.class));
    }

    /** The group slots' admission columns went with them; nothing reads or writes them. */
    @Test
    void admissionColumnsAreGone() {
        for (var column : List.of(
                List.of("conversation_member", "admission_id"), List.of("chat_lifecycle_gate", "admission_epoch"))) {
            assertEquals(0, jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema=DATABASE() AND table_name=? AND column_name=?
                """, Integer.class, column.get(0), column.get(1)), column.toString());
        }
    }

    @Test
    void turnAndReplyUniquenessAreScopedToTheirConversation() {
        insertTurn(100, 501, 701, 31);
        assertThrows(DataAccessException.class, () -> insertTurn(100, 502, 701, 31));
        insertTurn(100, 504, 702, 32);
        insertTurn(200, 501, 701, 31);
        jdbc.update("UPDATE agent_turn SET reply_message_id=901 WHERE conversation_id=100 AND turn_id=501");
        assertThrows(
                DataAccessException.class,
                () -> jdbc.update(
                        "UPDATE agent_turn SET reply_message_id=901 WHERE conversation_id=100 AND turn_id=504"));
        jdbc.update("UPDATE agent_turn SET reply_message_id=901 WHERE conversation_id=200 AND turn_id=501");
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM agent_turn", Integer.class));
    }

    @Test
    void anInFlightTurnRecordsWhereAndWhenItWasSent() {
        insertTurn(100, 501, 701, 31);
        assertEquals("queued", jdbc.queryForObject("SELECT state FROM agent_turn WHERE turn_id=501", String.class));
        assertThrows(
                DataAccessException.class, () -> jdbc.update("UPDATE agent_turn SET in_flight=TRUE WHERE turn_id=501"));
        jdbc.update(
                "UPDATE agent_turn SET in_flight=TRUE,sent_at=?,sent_connection_id='c1' WHERE turn_id=501",
                Timestamp.from(SENT));
        jdbc.update("UPDATE agent_turn SET state='cancelled',resolved_at=? WHERE turn_id=501", Timestamp.from(SENT));
        assertTrue(
                jdbc.queryForObject("SELECT in_flight FROM agent_turn WHERE turn_id=501", Boolean.class),
                "A stop keeps the slot until the connector confirms it");
    }

    @Test
    void invalidStatesAndRangesAreRejected() {
        insertTurn(100, 501, 701, 31);
        for (String change : List.of(
                "state='pending'",
                "state='dropped'",
                "state='received'",
                "state='REPLIED'",
                "state_version=0",
                "context_epoch=0",
                "context_to_seq=10",
                "context_from_seq=11")) {
            assertThrows(
                    DataAccessException.class,
                    () -> jdbc.update("UPDATE agent_turn SET " + change + " WHERE conversation_id=100 AND turn_id=501"),
                    change);
        }
        assertThrows(
                DataAccessException.class,
                () -> jdbc.update("INSERT INTO turn_thinking(conversation_id,turn_id,text,original_bytes,created_at) "
                        + "VALUES (100,501,'私密😀',1,UTC_TIMESTAMP(3))"));
    }

    @Test
    void contextPointerCanAdvanceWithoutLosingTheOldVersion() {
        jdbc.update("INSERT INTO agent_context(conversation_id,agent_id,context_epoch) VALUES (100,31,1)");
        insertVersion(100, 31, 1, "ctx-first", 1, null, 9);
        insertVersion(100, 31, 2, "ctx-next", 11, null, 10);
        jdbc.update("UPDATE agent_context SET context_epoch=2 WHERE conversation_id=100 AND agent_id=31");
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE agent_context SET context_epoch=0"));
        assertThrows(DataAccessException.class, () -> insertVersion(100, 31, 3, "ctx-next", 12, null, 11));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM agent_context_version", Integer.class));
    }

    private void insertTurn(long conversation, long turn, long trigger, long agent) {
        jdbc.update(
                """
            INSERT INTO agent_turn(
                conversation_id,turn_id,trigger_message_id,trigger_seq,agent_id,membership_id,
                context_epoch,context_from_seq,context_to_seq,prompt_version,state,
                trigger_sent_at,created_at,updated_at)
            VALUES (?,?,?,10,?,1001,1,1,9,'2026-11-12.1','queued',?,?,?)
            """,
                conversation,
                turn,
                trigger,
                agent,
                Timestamp.from(SENT),
                Timestamp.from(SENT),
                Timestamp.from(SENT));
    }

    private void insertVersion(
            long conversation, long agent, long epoch, String key, long from, Long to, long assembledThrough) {
        jdbc.update("""
            INSERT INTO agent_context_version(
                conversation_id,agent_id,context_epoch,context_key,from_seq,to_seq,context_seq,created_at)
            VALUES (?,?,?,?,?,?,?,?)
            """, conversation, agent, epoch, key, from, to, assembledThrough, Timestamp.from(SENT));
    }
}
