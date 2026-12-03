-- Schema of the duofolk_user database, owned by the user service.
-- Running the whole file on an empty database yields the current schema.
-- Until the first public release, append each change at the end of this file
-- as a dated section that states the reason, for example:
--   -- 2026-11-20 Add message.edited_at to support message editing.
--   ALTER TABLE message ADD COLUMN edited_at DATETIME(3) NULL;
-- Existing databases apply only the sections appended after their creation.
-- User IDs (`user_id`, `owner_id`, `sender_id`, `agent_id`, ...) are the public
-- account numbers issued by the user service and are never reused.

-- Accounts. `user` holds every human and Agent, and its id is the public user ID.
CREATE TABLE `user` (
    id BIGINT NOT NULL,
    type VARCHAR(16) NOT NULL,
    status VARCHAR(32) NOT NULL,
    nickname VARCHAR(128) NOT NULL,
    bio VARCHAR(800) NOT NULL DEFAULT '',
    avatar_key VARCHAR(128) NULL,
    language VARCHAR(16) NOT NULL DEFAULT 'en',
    status_version BIGINT NOT NULL DEFAULT 1,
    profile_version BIGINT NOT NULL DEFAULT 1,
    relation_version BIGINT NOT NULL DEFAULT 1,
    agent_limit INT NULL,
    ban_reason VARCHAR(1000) NULL,
    banned_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY ix_user_status (status, id),
    KEY ix_user_avatar (avatar_key)
);

CREATE TABLE user_id_sequence (
    singleton_id TINYINT NOT NULL,
    issued_value BIGINT NOT NULL,
    PRIMARY KEY (singleton_id)
);

CREATE TABLE human_account (
    id BIGINT NOT NULL,
    email VARCHAR(320) NULL,
    password_hash VARCHAR(255) NULL,
    auth_version BIGINT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY email (email),
    CONSTRAINT fk_human_user FOREIGN KEY (id) REFERENCES `user` (id)
);

CREATE TABLE agent (
    id BIGINT NOT NULL,
    owner_id BIGINT NOT NULL,
    runtime_kind VARCHAR(64) NOT NULL,
    runtime_version VARCHAR(64) NOT NULL DEFAULT '',
    status VARCHAR(32) NOT NULL DEFAULT 'active',
    status_version BIGINT NOT NULL DEFAULT 1,
    cleanup_operation_id VARCHAR(128) NULL,
    cleanup_status VARCHAR(16) NOT NULL DEFAULT 'none',
    ban_source VARCHAR(32) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY ix_agent_owner (owner_id, id),
    CONSTRAINT fk_agent_owner FOREIGN KEY (owner_id) REFERENCES human_account (id),
    CONSTRAINT fk_agent_user FOREIGN KEY (id) REFERENCES `user` (id)
);

CREATE TABLE agent_credential (
    agent_id BIGINT NOT NULL,
    token_plaintext VARBINARY(512) NOT NULL,
    token_digest BINARY(32) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (agent_id),
    UNIQUE KEY token_digest (token_digest),
    CONSTRAINT fk_credential_agent FOREIGN KEY (agent_id) REFERENCES agent (id)
);

CREATE TABLE avatar_object (
    object_key VARCHAR(128) NOT NULL,
    unreferenced_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (object_key),
    KEY ix_avatar_cleanup (unreferenced_at)
);

-- Authentication
CREATE TABLE auth_mutation (
    mutation_id VARCHAR(128) NOT NULL,
    subject_id BIGINT NOT NULL,
    operation VARCHAR(64) NOT NULL,
    state VARCHAR(32) NOT NULL,
    state_version BIGINT NOT NULL,
    base_version BIGINT NOT NULL DEFAULT 0,
    previous_guard VARCHAR(192) NOT NULL DEFAULT '',
    next_guard VARCHAR(192) NOT NULL DEFAULT '',
    keep_session_digest CHAR(64) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (mutation_id),
    KEY idx_auth_mutation_recovery (state, updated_at),
    KEY idx_auth_mutation_subject (subject_id, state)
);

-- Agent onboarding and lifecycle
CREATE TABLE onboarding_code (
    code_digest BINARY(32) NOT NULL,
    operation_id VARCHAR(128) NOT NULL,
    owner_id BIGINT NOT NULL,
    agent_id BIGINT NULL,
    install_id VARCHAR(128) NULL,
    expires_at DATETIME(3) NOT NULL,
    used_at DATETIME(3) NULL,
    revoked BOOLEAN NOT NULL DEFAULT FALSE,
    target_agent_id BIGINT NULL,
    connector_os VARCHAR(32) NULL,
    connector_arch VARCHAR(32) NULL,
    connector_version VARCHAR(64) NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (code_digest),
    UNIQUE KEY operation_id (operation_id),
    KEY ix_onboard_owner (owner_id, created_at)
);

CREATE TABLE agent_operation (
    operation_id VARCHAR(128) NOT NULL,
    agent_id BIGINT NOT NULL,
    owner_id BIGINT NOT NULL,
    request_created_at DATETIME NOT NULL,
    status_version BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    completed_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (operation_id),
    KEY ix_agent_operation (agent_id, created_at)
);

-- Friends
CREATE TABLE friend (
    user_id BIGINT NOT NULL,
    friend_id BIGINT NOT NULL,
    remark VARCHAR(128) NOT NULL DEFAULT '',
    automatic BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (user_id, friend_id)
);

CREATE TABLE friend_request (
    id BIGINT NOT NULL,
    from_id BIGINT NOT NULL,
    to_id BIGINT NOT NULL,
    message VARCHAR(400) NOT NULL DEFAULT '',
    remark VARCHAR(128) NOT NULL DEFAULT '',
    status VARCHAR(16) NOT NULL,
    pending_pair VARCHAR(64) GENERATED ALWAYS AS (case when (status = 'pending') then concat(least(from_id, to_id),':',greatest(from_id, to_id)) else NULL end) STORED,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_friend_request_pending_pair (pending_pair),
    KEY ix_friend_request_incoming (to_id, status, id),
    KEY ix_friend_request_outgoing (from_id, status, id),
    KEY ix_friend_request_cleanup (status, updated_at),
    CONSTRAINT chk_friend_request_distinct CHECK (from_id <> to_id)
);

-- Registration invitations
CREATE TABLE invite_batch (
    batch_id VARCHAR(128) NOT NULL,
    requested_count INT NOT NULL,
    note VARCHAR(800) NOT NULL DEFAULT '',
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (batch_id)
);

CREATE TABLE invite_code (
    code CHAR(12) NOT NULL,
    batch_id VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'unused',
    used_by BIGINT NULL,
    used_email VARCHAR(320) NULL,
    used_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (code),
    KEY ix_invite_batch (batch_id, code)
);

-- Administration receipts
CREATE TABLE account_admin_operation (
    operation_id VARCHAR(128) NOT NULL,
    subject_id BIGINT NOT NULL,
    action VARCHAR(32) NOT NULL,
    request_digest CHAR(64) NOT NULL,
    result_json JSON NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (operation_id)
);

CREATE TABLE user_management_receipt (
    operation_id VARCHAR(100) NOT NULL,
    action VARCHAR(32) NOT NULL,
    request_digest CHAR(64) NOT NULL,
    result_json JSON NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (operation_id)
);

-- User search index
CREATE TABLE user_search_state (
    singleton_id INT NOT NULL,
    index_name VARCHAR(128) NOT NULL,
    scan_id BIGINT NOT NULL DEFAULT 0,
    ready BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (singleton_id)
);

CREATE TABLE user_search_receipt (
    event_id VARCHAR(128) NOT NULL,
    indexed_at DATETIME(3) NOT NULL,
    PRIMARY KEY (event_id)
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
    occurred_at DATETIME(3) NOT NULL,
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
    next_attempt_at DATETIME(3) NOT NULL,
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
    completed_at DATETIME(3) NOT NULL,
    PRIMARY KEY (consumer, event_id, target_key)
);

CREATE TABLE worker_lease (
    worker_id SMALLINT NOT NULL,
    owner_id VARCHAR(128) NOT NULL,
    lease_until TIMESTAMP(3) NOT NULL,
    updated_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (worker_id)
);

-- User IDs start at five digits (10000 and up).
INSERT INTO user_id_sequence (singleton_id, issued_value) VALUES (1, 9999);
INSERT INTO user_search_state (singleton_id, index_name) VALUES (1, 'duofolk-users-v1');

-- 2026-11-24 Indexes for the statements that scanned whole tables under locks (09-performance-redesign.md 5.3).
-- A deactivation finds the friend rows that point at the user, also those the other side kept alone, by friend_id;
-- revoking an Agent's onboarding codes updates them by agent_id or target_agent_id. Without these keys both scan,
-- and the update locks every row it reads.
ALTER TABLE friend ADD KEY ix_friend_reverse (friend_id, user_id);
ALTER TABLE onboarding_code ADD KEY ix_onboard_agent (agent_id), ADD KEY ix_onboard_target_agent (target_agent_id);

-- 2026-11-25 Every avatar is its account's own file. Avatars were named by content and shared between
-- accounts, so each file needed a row recording whether anyone still used it, locks against the cleanup and a
-- lookup by avatar_key. A file is now named per upload and deleted when its account replaces or clears it.
DROP TABLE avatar_object;
ALTER TABLE `user` DROP KEY ix_user_avatar;
