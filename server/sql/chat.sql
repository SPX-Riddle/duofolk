-- Schema of the duofolk_chat database, owned by the chat service.
-- Running the whole file on an empty database yields the current schema.
-- Until the first public release, append each change at the end of this file
-- as a dated section that states the reason, for example:
--   -- 2026-11-20 Add message.edited_at to support message editing.
--   ALTER TABLE message ADD COLUMN edited_at DATETIME(3) NULL;
-- Existing databases apply only the sections appended after their creation.
-- User IDs (`user_id`, `owner_id`, `sender_id`, `agent_id`, ...) are the public
-- account numbers issued by the user service and are never reused.

-- Conversations, groups and membership
CREATE TABLE conversation (
    id BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    first_user_id BIGINT NULL,
    second_user_id BIGINT NULL,
    relationship_active BOOLEAN NOT NULL DEFAULT FALSE,
    first_relation_version BIGINT NOT NULL DEFAULT 0,
    second_relation_version BIGINT NOT NULL DEFAULT 0,
    last_seq BIGINT NOT NULL DEFAULT 0,
    fanout_seq BIGINT NOT NULL DEFAULT 0,
    expired_before_seq BIGINT NOT NULL DEFAULT 0,
    activity_version BIGINT NOT NULL DEFAULT 1,
    fanout_pending BOOLEAN GENERATED ALWAYS AS (fanout_seq < last_seq) STORED,
    projected_version BIGINT NOT NULL DEFAULT 0,
    fanout_attempts INT NOT NULL DEFAULT 0,
    fanout_retry_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    last_mention_all_seq BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(3) NOT NULL,
    updated_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (id),
    KEY ix_conversation_fanout (fanout_pending, updated_at, id),
    KEY ix_fanout_retry (fanout_pending, fanout_retry_at, id),
    CONSTRAINT ck_conversation_kind CHECK (kind in ('direct','system','group')),
    CONSTRAINT ck_conversation_pair CHECK (((kind = 'direct') and (first_user_id is not null) and (second_user_id is not null) and (first_user_id < second_user_id)) or ((kind = 'system') and (first_user_id is not null) and (second_user_id is null)) or (kind = 'group')),
    CONSTRAINT ck_conversation_sequence CHECK ((last_seq >= fanout_seq) and (fanout_seq >= 0))
);

CREATE TABLE chat_group (
    conversation_id BIGINT NOT NULL,
    name VARCHAR(128) NOT NULL,
    owner_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'active',
    PRIMARY KEY (conversation_id)
);

CREATE TABLE conversation_member (
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    membership_id BIGINT NOT NULL,
    role VARCHAR(16) NOT NULL DEFAULT 'member',
    view_version BIGINT NOT NULL DEFAULT 1,
    visible_from_seq BIGINT NOT NULL DEFAULT 1,
    read_seq BIGINT NOT NULL DEFAULT 0,
    hidden_at_seq BIGINT NULL,
    joined_at TIMESTAMP(3) NOT NULL,
    admission_id VARCHAR(64) NULL,
    user_type VARCHAR(16) NULL,
    owner_id BIGINT NULL,
    last_mention_seq BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (conversation_id, user_id),
    UNIQUE KEY uq_membership (conversation_id, membership_id),
    KEY ix_user_conversations (user_id, conversation_id),
    KEY ix_user_membership (user_id, membership_id),
    CONSTRAINT ck_member_view CHECK ((view_version > 0) and (visible_from_seq > 0) and (read_seq >= 0))
);

CREATE TABLE conversation_member_block (
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    blocked_epoch BIGINT NOT NULL,
    updated_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, user_id)
);

CREATE TABLE conversation_directory (
    kind VARCHAR(16) NOT NULL,
    first_user_id BIGINT NOT NULL,
    second_user_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (kind, first_user_id, second_user_id),
    UNIQUE KEY uq_directory_conversation (conversation_id),
    CONSTRAINT ck_directory_key CHECK (((kind = 'direct') and (first_user_id > 0) and (first_user_id < second_user_id)) or ((kind = 'system') and (first_user_id > 0) and (second_user_id = 0)))
);

CREATE TABLE conversation_creation_task (
    event_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    purpose VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    conversation_id BIGINT NOT NULL,
    command JSON NOT NULL,
    recovery_generation BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP(3) NOT NULL,
    completed_at TIMESTAMP(3) NULL,
    PRIMARY KEY (event_id, purpose, conversation_id),
    KEY ix_creation_due (recovery_generation, state, next_attempt_at, conversation_id)
);

CREATE TABLE group_creation (
    user_id BIGINT NOT NULL,
    request_id VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    conversation_id BIGINT NOT NULL,
    digest CHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'pending',
    PRIMARY KEY (user_id, request_id)
);

-- Per-user conversation lists
CREATE TABLE user_conversation_directory (
    user_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    membership_id BIGINT NULL,
    operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    updated_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (user_id, conversation_id),
    KEY ix_directory_membership (user_id, membership_id)
);

CREATE TABLE user_conversation_projection (
    user_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    activity_at TIMESTAMP(3) NOT NULL,
    source_version BIGINT NOT NULL,
    visible BOOLEAN NOT NULL,
    PRIMARY KEY (user_id, conversation_id),
    KEY ix_conversation_page (user_id, visible, activity_at DESC, conversation_id DESC)
);

CREATE TABLE user_conversation_version (
    user_id BIGINT NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    PRIMARY KEY (user_id)
);

CREATE TABLE conversation_projection_task (
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'pending',
    PRIMARY KEY (conversation_id, user_id),
    KEY ix_projection_pending (state, conversation_id)
);

CREATE TABLE conversation_projection_rebuild (
    id INT NOT NULL,
    generation VARCHAR(64) NOT NULL,
    cursor_conversation BIGINT NOT NULL DEFAULT 0,
    state VARCHAR(16) NOT NULL,
    PRIMARY KEY (id)
);

-- Group admission and group slots
CREATE TABLE group_admission (
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    operation_id VARCHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL,
    admission_epoch BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (conversation_id, user_id, operation_id),
    KEY ix_admission_state (conversation_id, user_id, state)
);

CREATE TABLE admission_decision (
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    admission_epoch BIGINT NOT NULL,
    decision VARCHAR(16) NOT NULL,
    membership_id BIGINT NULL,
    updated_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, user_id, operation_id),
    KEY ix_admission_decision_conversation (conversation_id, user_id, decision)
);

CREATE TABLE group_slot (
    user_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    operation_id VARCHAR(64) NOT NULL,
    reserved_at TIMESTAMP(3) NOT NULL,
    checked_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    admission_epoch BIGINT NOT NULL DEFAULT 0,
    state VARCHAR(16) NOT NULL DEFAULT 'reserved',
    PRIMARY KEY (user_id, conversation_id),
    KEY ix_slot_recovery (reserved_at),
    KEY ix_slot_release (user_id, conversation_id, state)
);

CREATE TABLE group_slot_owner (
    user_id BIGINT NOT NULL,
    PRIMARY KEY (user_id)
);

CREATE TABLE group_slot_operation (
    user_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    admission_epoch BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    release_state VARCHAR(16) NOT NULL DEFAULT 'none',
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    last_error VARCHAR(512) NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id, conversation_id, operation_id),
    KEY ix_slot_operation_due (release_state, next_attempt_at),
    KEY ix_slot_operation_user (user_id, conversation_id, state)
);

CREATE TABLE group_slot_release (
    user_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'pending',
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP(3) NOT NULL,
    last_error VARCHAR(512) NULL,
    created_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (user_id, conversation_id, operation_id),
    KEY ix_slot_release_due (state, next_attempt_at)
);

-- Messages
CREATE TABLE message (
    conversation_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    seq BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    sender_id BIGINT NULL,
    sender_type VARCHAR(16) NULL,
    content JSON NULL,
    mentions JSON NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'normal',
    message_version BIGINT NOT NULL DEFAULT 1,
    request_kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    client_request_id VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    turn_id BIGINT NULL,
    sent_at TIMESTAMP(3) NOT NULL,
    trigger_message_id BIGINT NULL,
    quote_message_id BIGINT NULL,
    PRIMARY KEY (conversation_id, id),
    UNIQUE KEY uq_message_sequence (conversation_id, seq),
    UNIQUE KEY uq_message_request (conversation_id, sender_id, request_kind, client_request_id),
    UNIQUE KEY uq_message_turn (conversation_id, turn_id),
    KEY ix_message_retention (sent_at, conversation_id, id),
    CONSTRAINT ck_message_kind CHECK (kind in ('user','system')),
    CONSTRAINT ck_message_sequence CHECK ((seq > 0) and (message_version > 0)),
    CONSTRAINT ck_message_status CHECK (status in ('normal','recalled'))
);

CREATE TABLE message_send_receipt (
    conversation_id BIGINT NOT NULL,
    sender_id BIGINT NOT NULL,
    operation VARCHAR(32) NOT NULL,
    client_request_id VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    request_digest CHAR(64) NOT NULL,
    request_created_at TIMESTAMP(3) NOT NULL,
    message_id BIGINT NOT NULL,
    seq BIGINT NOT NULL,
    committed_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, sender_id, operation, client_request_id),
    KEY ix_send_receipt_expiry (committed_at)
);

CREATE TABLE message_attachment (
    conversation_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    object_id BIGINT NOT NULL,
    name VARCHAR(255) NOT NULL,
    mime_type VARCHAR(255) NOT NULL,
    purpose VARCHAR(32) NOT NULL,
    state VARCHAR(32) NOT NULL,
    published_at TIMESTAMP(3) NOT NULL,
    expires_at TIMESTAMP(3) NOT NULL,
    size_bytes BIGINT NOT NULL DEFAULT 0,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    source_conversation_id BIGINT NULL,
    PRIMARY KEY (conversation_id, id),
    KEY ix_message_attachments (conversation_id, message_id),
    KEY ix_object_references (conversation_id, object_id, state),
    KEY ix_reference_expiry (state, expires_at),
    KEY ix_attachment_shared_object (source_conversation_id, object_id, state, expires_at)
);

CREATE TABLE message_quote (
    conversation_id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    quote_index TINYINT NOT NULL,
    source_message_id BIGINT NOT NULL,
    PRIMARY KEY (conversation_id, message_id, quote_index),
    KEY ix_message_quote_source (conversation_id, source_message_id)
);

CREATE TABLE message_reaction (
    conversation_id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    emoji VARCHAR(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    PRIMARY KEY (conversation_id, message_id, user_id, emoji)
);

CREATE TABLE message_forward_entry (
    conversation_id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    entry_index INT NOT NULL,
    snapshot JSON NOT NULL,
    PRIMARY KEY (conversation_id, message_id, entry_index)
);

CREATE TABLE message_deletion (
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    deleted_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, user_id, message_id)
);

CREATE TABLE message_index_task (
    conversation_id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    sent_at TIMESTAMP(3) NOT NULL,
    operation VARCHAR(16) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'pending',
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, message_id),
    KEY ix_index_pending (state, next_attempt_at)
);

CREATE TABLE message_search_rebuild (
    id INT NOT NULL,
    generation VARCHAR(64) NOT NULL,
    cursor_conversation BIGINT NOT NULL DEFAULT 0,
    cursor_message BIGINT NOT NULL DEFAULT 0,
    state VARCHAR(16) NOT NULL,
    PRIMARY KEY (id)
);

-- Attachments
CREATE TABLE attachment_upload (
    conversation_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    uploader_id BIGINT NOT NULL,
    client_request_id VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    object_key VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    declared_bytes BIGINT NOT NULL,
    declared_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(255) NOT NULL,
    mime_type VARCHAR(255) NOT NULL,
    purpose VARCHAR(32) NOT NULL,
    turn_id BIGINT NULL,
    state VARCHAR(32) NOT NULL,
    verified_object_id BIGINT NULL,
    bound_message_id BIGINT NULL,
    expires_at TIMESTAMP(3) NOT NULL,
    capability_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    upload_started_at TIMESTAMP(3) NULL,
    created_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, id),
    UNIQUE KEY uq_upload_request (conversation_id, uploader_id, client_request_id),
    UNIQUE KEY uq_upload_key (object_key),
    KEY ix_upload_expiry (state, expires_at),
    CONSTRAINT ck_upload_bytes CHECK (declared_bytes >= 0)
);

CREATE TABLE attachment_object (
    conversation_id BIGINT NOT NULL,
    id BIGINT NOT NULL,
    instance_namespace VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    uploader_id BIGINT NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actual_bytes BIGINT NOT NULL,
    object_key VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(32) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, id),
    UNIQUE KEY uq_attachment_key (object_key),
    KEY ix_attachment_content (conversation_id, uploader_id, instance_namespace, sha256, state),
    KEY ix_attachment_gc (state, conversation_id, id)
);

CREATE TABLE attachment_transfer (
    object_key VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    conversation_id BIGINT NOT NULL,
    upload_id BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (object_key),
    KEY ix_transfer_cleanup (state, created_at)
);

-- Agent connections and turns
CREATE TABLE agent_connection (
    agent_id BIGINT NOT NULL,
    connection_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    connector_instance_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    replica_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    account_status_version BIGINT NOT NULL,
    connected_at TIMESTAMP(3) NOT NULL,
    connector_version MEDIUMTEXT,
    PRIMARY KEY (agent_id),
    KEY ix_agent_replica (replica_id, agent_id)
);

CREATE TABLE agent_last_online (
    agent_id BIGINT NOT NULL,
    observed_at DATETIME(3) NOT NULL,
    PRIMARY KEY (agent_id)
);

CREATE TABLE agent_context (
    conversation_id BIGINT NOT NULL,
    agent_id BIGINT NOT NULL,
    context_epoch BIGINT NOT NULL,
    PRIMARY KEY (conversation_id, agent_id),
    CONSTRAINT ck_agent_context_epoch CHECK (context_epoch > 0)
);

CREATE TABLE agent_context_version (
    conversation_id BIGINT NOT NULL,
    agent_id BIGINT NOT NULL,
    context_epoch BIGINT NOT NULL,
    context_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    from_seq BIGINT NOT NULL,
    to_seq BIGINT NULL,
    context_seq BIGINT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, agent_id, context_epoch),
    UNIQUE KEY uq_context_key (conversation_id, agent_id, context_key),
    CONSTRAINT ck_context_epoch CHECK (context_epoch > 0),
    CONSTRAINT ck_context_range CHECK ((from_seq > 0) and (context_seq >= (from_seq - 1)) and ((to_seq is null) or ((to_seq >= from_seq) and (context_seq < to_seq))))
);

CREATE TABLE agent_turn (
    conversation_id BIGINT NOT NULL,
    turn_id BIGINT NOT NULL,
    trigger_message_id BIGINT NOT NULL,
    trigger_seq BIGINT NOT NULL,
    agent_id BIGINT NOT NULL,
    membership_id BIGINT NOT NULL,
    context_epoch BIGINT NOT NULL,
    context_from_seq BIGINT NOT NULL,
    context_to_seq BIGINT NOT NULL,
    prompt_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'pending',
    state_version BIGINT NOT NULL DEFAULT 1,
    trigger_sent_at TIMESTAMP(3) NOT NULL,
    received_at TIMESTAMP(3) NULL,
    result_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reply_message_id BIGINT NULL,
    error JSON NULL,
    model VARCHAR(255) NULL,
    cancel_reason VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    resolved_at TIMESTAMP(3) NULL,
    trigger_sender_id BIGINT NULL,
    trigger_sender_type VARCHAR(16) NULL,
    trigger_membership_id BIGINT NULL,
    owner_id BIGINT NULL,
    recovery_generation BIGINT NOT NULL DEFAULT 0,
    sent_at TIMESTAMP(3) NULL,
    sent_connection_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    in_flight BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL,
    updated_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, turn_id),
    UNIQUE KEY uq_turn_trigger (conversation_id, trigger_message_id, agent_id),
    UNIQUE KEY uq_turn_reply (conversation_id, reply_message_id),
    KEY ix_turn_context (conversation_id, agent_id, context_epoch, state, turn_id),
    KEY ix_turn_retention (resolved_at, conversation_id, turn_id),
    KEY ix_turn_sender (conversation_id, trigger_sender_id, trigger_message_id, turn_id),
    KEY ix_turn_queue (conversation_id, agent_id, in_flight, state, turn_id),
    KEY ix_turn_agent (agent_id, state, conversation_id),
    KEY ix_turn_flight (agent_id, in_flight, conversation_id),
    KEY ix_turn_waiting (state, created_at, agent_id),
    CONSTRAINT ck_turn_flight CHECK ((0 = in_flight) or ((sent_at is not null) and (sent_connection_id is not null))),
    CONSTRAINT ck_turn_history CHECK ((context_from_seq > 0) and (context_to_seq >= (context_from_seq - 1)) and (context_to_seq < trigger_seq)),
    CONSTRAINT ck_turn_sequence CHECK ((trigger_seq > 0) and (membership_id > 0) and (context_epoch > 0) and (state_version > 0)),
    CONSTRAINT ck_turn_state CHECK (state in ('queued','processing','replied','noReply','failed','cancelled','undelivered','skipped'))
);

-- Thinking is stored once per turn, whatever the outcome, apart from agent_turn so that
-- queue scans stay narrow. Only the Agent owner may read it; it expires after the retention period.
CREATE TABLE turn_thinking (
    conversation_id BIGINT NOT NULL,
    turn_id BIGINT NOT NULL,
    text MEDIUMTEXT NOT NULL,
    truncated BOOLEAN NOT NULL DEFAULT FALSE,
    original_bytes BIGINT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, turn_id),
    KEY ix_thinking_expiry (created_at, conversation_id, turn_id),
    CONSTRAINT ck_thinking_size CHECK ((length(text) <= 65536) and (original_bytes >= length(text)))
);

CREATE TABLE turn_member_fence (
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    membership_id BIGINT NOT NULL,
    through_seq BIGINT NOT NULL,
    PRIMARY KEY (conversation_id, user_id, membership_id)
);

CREATE TABLE turn_reset_receipt (
    conversation_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    request_id VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    result JSON NOT NULL,
    created_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, actor_id, request_id)
);

-- Account state received from the user service
CREATE TABLE chat_account_event (
    task_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(128) NOT NULL,
    payload JSON NOT NULL,
    recovery_generation BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP(3) NOT NULL,
    received_at TIMESTAMP(3) NOT NULL,
    completed_at TIMESTAMP(3) NULL,
    PRIMARY KEY (task_id),
    UNIQUE KEY uq_account_event (event_id),
    KEY ix_account_event_due (recovery_generation, state, next_attempt_at, task_id)
);

CREATE TABLE chat_lifecycle_gate (
    user_id BIGINT NOT NULL,
    status_version BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    admission_epoch BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id)
);

CREATE TABLE chat_lifecycle_operation (
    event_id VARCHAR(128) NOT NULL,
    user_id BIGINT NOT NULL,
    status_version BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    enumeration_complete BOOLEAN NOT NULL DEFAULT FALSE,
    cursor_conversation BIGINT NOT NULL DEFAULT 0,
    completed BOOLEAN NOT NULL DEFAULT FALSE,
    membership_high_water BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (event_id)
);

CREATE TABLE chat_lifecycle_target (
    event_id VARCHAR(128) NOT NULL,
    conversation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    membership_id BIGINT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'pending',
    operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    PRIMARY KEY (event_id, conversation_id, user_id),
    KEY ix_target_state (event_id, state)
);

CREATE TABLE chat_lifecycle_progress (
    event_id VARCHAR(128) NOT NULL,
    user_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    membership_id BIGINT NULL,
    retain_membership BOOLEAN NOT NULL DEFAULT FALSE,
    state VARCHAR(16) NOT NULL DEFAULT 'pending',
    PRIMARY KEY (event_id, user_id, conversation_id),
    KEY ix_lifecycle_progress_state (event_id, state)
);

CREATE TABLE chat_warning (
    operation_id VARCHAR(128) NOT NULL,
    user_id BIGINT NOT NULL,
    owner_id BIGINT NULL,
    digest CHAR(64) NOT NULL,
    text TEXT NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'pending',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (operation_id)
);

CREATE TABLE notification_dedup (
    conversation_id BIGINT NOT NULL,
    event_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    purpose VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    message_id BIGINT NULL,
    completed_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (conversation_id, event_id, purpose)
);

-- Reliable events and ID worker leases
CREATE TABLE outbox_event (
    event_id VARCHAR(128) NOT NULL,
    topic VARCHAR(255) NOT NULL,
    event_type VARCHAR(128) NOT NULL,
    schema_version INT NOT NULL,
    aggregate_type VARCHAR(128) NOT NULL,
    aggregate_id VARCHAR(128) NOT NULL,
    aggregate_version VARCHAR(64) NULL,
    payload JSON NOT NULL,
    occurred_at TIMESTAMP(3) NOT NULL,
    traceparent VARCHAR(55) NULL,
    recovery_generation BIGINT NOT NULL DEFAULT 0,
    enumeration_cursor VARCHAR(1024) NULL,
    enumeration_complete BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (event_id)
);

CREATE TABLE business_task (
    task_id VARCHAR(128) NOT NULL,
    purpose VARCHAR(128) NOT NULL,
    target_key VARCHAR(255) NOT NULL,
    state VARCHAR(16) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP(3) NOT NULL,
    event_id VARCHAR(128) NULL,
    claim_token VARCHAR(36) NULL,
    completed_at TIMESTAMP(3) NULL,
    PRIMARY KEY (task_id),
    UNIQUE KEY uq_task_target (event_id, purpose, target_key),
    KEY ix_task_due (state, next_attempt_at)
);

CREATE TABLE consumed_event (
    consumer VARCHAR(128) NOT NULL,
    event_id VARCHAR(128) NOT NULL,
    target_key VARCHAR(255) NOT NULL,
    completed_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (consumer, event_id, target_key)
);

CREATE TABLE worker_lease (
    worker_id SMALLINT NOT NULL,
    owner_id VARCHAR(128) NOT NULL,
    lease_until TIMESTAMP(3) NOT NULL,
    updated_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (worker_id)
);

-- 2026-11-20 Message flow redesign.
-- The replica that commits a message delivers it right after the commit; fanout_state stays 0
-- until that delivery and its search task are done, and a scan repeats unfinished deliveries.
-- Rows that exist already were delivered by the old fanout.
ALTER TABLE message ADD COLUMN fanout_state TINYINT NOT NULL DEFAULT 1;
ALTER TABLE message ALTER COLUMN fanout_state SET DEFAULT 0;
ALTER TABLE message ADD KEY ix_message_fanout (fanout_state, id);
-- Each person's change stream in Redis replaces the per-user projections, view versions and
-- conversation fanout cursors; conversation lists are read from conversation_member, and a
-- repeated send is answered from the message's own request key instead of a receipt table.
ALTER TABLE conversation DROP CHECK ck_conversation_sequence;
ALTER TABLE conversation DROP KEY ix_conversation_fanout, DROP KEY ix_fanout_retry;
ALTER TABLE conversation DROP COLUMN fanout_pending;
ALTER TABLE conversation DROP COLUMN fanout_seq, DROP COLUMN activity_version, DROP COLUMN projected_version,
    DROP COLUMN fanout_attempts, DROP COLUMN fanout_retry_at;
ALTER TABLE conversation_member DROP CHECK ck_member_view;
ALTER TABLE conversation_member DROP COLUMN view_version,
    ADD CONSTRAINT ck_member_view CHECK ((visible_from_seq > 0) and (read_seq >= 0));
DROP TABLE user_conversation_projection, user_conversation_version, conversation_projection_task,
    conversation_projection_rebuild, message_send_receipt;

-- 2026-11-20 Member types for every conversation kind.
-- Delivery writes change streams only for human members and creates turns only for the others, so
-- every member row must say which it is. Direct and system conversations now record the type and
-- owner from the user service when they are created, as group admissions already did.
-- Direct and system members written before this change have no type, so this statement fails on
-- such a database; development and test databases are rebuilt instead (no data migration before release).
ALTER TABLE conversation_member MODIFY COLUMN user_type VARCHAR(16) NOT NULL;

-- 2026-11-24 Remove the per-user group quota (09-performance-redesign.md sections 3.1 and 10).
-- Joining a group no longer reserves a quota slot in its own transaction, waits for an admission verdict
-- and releases the slot later: a member row is written in the group's one transaction. That a deactivated
-- or banned account cannot be added is checked against chat_lifecycle_gate by the statement that writes
-- the member rows, so the admission records and per-conversation blocks are no longer needed either.
DROP TABLE group_slot, group_slot_owner, group_slot_operation, group_slot_release, group_admission,
    admission_decision, conversation_member_block;

-- 2026-11-24 Handle each account event in one transaction (09-performance-redesign.md sections 3.1, 5.5 and 10).
-- An event's deduplication row (chat_account_event), the direct or system conversation it finds by its unique
-- key or creates, the members and the notice commit together, and the broker message is acknowledged after the
-- commit; a failure is delivered again by RocketMQ. The conversation directory, the creation tasks, the
-- per-conversation notification receipts and the scans that retried them go away. A system conversation stores
-- second_user_id = 0 so that the one key covers both kinds.
ALTER TABLE conversation DROP CHECK ck_conversation_pair;
UPDATE conversation SET second_user_id = 0 WHERE kind = 'system';
ALTER TABLE conversation
    ADD CONSTRAINT ck_conversation_pair CHECK (((kind = 'direct') and (first_user_id is not null) and (second_user_id is not null) and (first_user_id < second_user_id)) or ((kind = 'system') and (first_user_id is not null) and (second_user_id is not null) and (second_user_id = 0)) or (kind = 'group')),
    ADD UNIQUE KEY uq_conversation_pair (kind, first_user_id, second_user_id);
DROP TABLE conversation_directory, conversation_creation_task, user_conversation_directory, notification_dedup;
ALTER TABLE chat_account_event DROP KEY ix_account_event_due, DROP COLUMN attempts, DROP COLUMN next_attempt_at;
-- Deactivations and bans still work through the user's conversations in batches, one transaction each, and keep
-- their cursor here (5.3 rule 8). The memberships themselves are the list of targets, so the per-target rows go.
-- Only an Agent's deactivation reports its finished cleanup to the user service; receipt_pending says it is due.
DROP TABLE chat_lifecycle_target, chat_lifecycle_progress;
ALTER TABLE chat_lifecycle_operation DROP COLUMN enumeration_complete, DROP COLUMN membership_high_water,
    ADD COLUMN task_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    ADD COLUMN receipt_pending BOOLEAN NOT NULL DEFAULT FALSE,
    ADD KEY ix_lifecycle_open (completed, receipt_pending);
-- Chat neither publishes nor consumes through the shared outbox tables; they were created here by mistake.
DROP TABLE outbox_event, business_task, consumed_event;

-- 2026-11-24 Create a group in one transaction (09-performance-redesign.md sections 5.3 and 10).
-- The group row is now the creation request's idempotency key: a repeated request with the same client request ID
-- finds it by uq_group_request and compares the digest, so the separate creation record goes. Groups created
-- before this change have no creator and no request.
ALTER TABLE chat_group
    ADD COLUMN creator_id BIGINT NULL,
    ADD COLUMN client_request_id VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    ADD COLUMN request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD UNIQUE KEY uq_group_request (creator_id, client_request_id);
DROP TABLE group_creation;

-- 2026-11-24 Drop the admission columns left behind by the group slots (09-performance-redesign.md section 10).
-- With group slots and admission records gone, a member row's admission and the lifecycle gate's admission epoch
-- have no meaning; nothing reads or writes them any more.
ALTER TABLE conversation_member DROP COLUMN admission_id;
ALTER TABLE chat_lifecycle_gate DROP COLUMN admission_epoch;

-- 2026-11-24 Claim unfinished account cleanups (09-performance-redesign.md section 5.7 rule 3).
-- Every replica's lifecycle scan took the same open operations every second and raced through their batches:
-- the batch transaction kept the result right, but each replica read the pages and reserved message numbers
-- again, and could send a receipt twice. The replica that opened an operation and each scan now claim it with
-- one statement; every batch extends the claim, and a replica that stops leaves it to a scan once it lapses.
ALTER TABLE chat_lifecycle_operation
    ADD COLUMN claimed_by VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN claimed_until TIMESTAMP(3) NULL;

-- 2026-11-25 An upload keeps its own object (05 4.2). Reusing an identical earlier object of the uploader only
-- happened after the bytes had been uploaded, so it saved no transfer, and it added a locking lookup and orphaned
-- copies to clean. The key served only that lookup.
ALTER TABLE attachment_object DROP KEY ix_attachment_content;
