-- Schema of the duofolk_admin database, owned by the admin service.
-- Running the whole file on an empty database yields the current schema.
-- Until the first public release, append each change at the end of this file
-- as a dated section that states the reason, for example:
--   -- 2026-11-20 Add message.edited_at to support message editing.
--   ALTER TABLE message ADD COLUMN edited_at DATETIME(3) NULL;
-- Existing databases apply only the sections appended after their creation.
-- `target_id` of a user operation is the public user ID issued by the user service.

-- Administrator accounts
CREATE TABLE admin_account (
    id BIGINT NOT NULL,
    username VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'enabled',
    must_change_password BOOLEAN NOT NULL DEFAULT TRUE,
    auth_version BIGINT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY username (username),
    CONSTRAINT admin_role CHECK (role in ('admin','superAdmin')),
    CONSTRAINT admin_status CHECK (status in ('enabled','disabled'))
);

CREATE TABLE admin_account_lock (
    id INT NOT NULL,
    PRIMARY KEY (id)
);

CREATE TABLE auth_mutation (
    mutation_id VARCHAR(128) NOT NULL,
    subject_id BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    base_version BIGINT NOT NULL,
    next_version BIGINT NOT NULL,
    previous_guard VARCHAR(160) NOT NULL,
    next_guard VARCHAR(160) NOT NULL,
    keep_digest CHAR(64) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (mutation_id),
    KEY admin_auth_pending (state, updated_at),
    KEY admin_auth_subject (subject_id, state)
);

-- Management operations
CREATE TABLE admin_operation (
    operation_id VARCHAR(128) NOT NULL,
    operator_id BIGINT NOT NULL,
    action VARCHAR(64) NOT NULL,
    target_type VARCHAR(64) NOT NULL,
    target_id BIGINT NULL,
    state VARCHAR(16) NOT NULL,
    error_code INT NULL,
    request_digest CHAR(64) NULL,
    target_service VARCHAR(16) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (operation_id),
    KEY admin_pending (state, updated_at)
);

-- ID worker leases
CREATE TABLE worker_lease (
    worker_id SMALLINT NOT NULL,
    owner_id VARCHAR(128) NOT NULL,
    lease_until TIMESTAMP(3) NOT NULL,
    updated_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (worker_id)
);

INSERT INTO admin_account_lock (id) VALUES (1);
