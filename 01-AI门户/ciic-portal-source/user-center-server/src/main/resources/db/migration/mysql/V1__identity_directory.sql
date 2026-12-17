-- MySQL / PolarDB-X variant of the identity directory schema.
-- Differences from the PostgreSQL baseline, all deliberate:
--   * no FOREIGN KEY constraints (PolarDB-X does not enforce them); consistency
--     is guaranteed by unique keys plus application-level upserts,
--   * no CHECK constraints (not enforced by PolarDB-X); validation lives in the application,
--   * json columns instead of text[] arrays for application policies,
--   * timestamp(6) instead of timestamptz; instants are preserved by the JDBC URL
--     parameters preserveInstants=true&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true,
--   * uc_advisory_lock replaces PostgreSQL advisory locks (see SqlDialect).
CREATE TABLE uc_user (
    id varchar(36) PRIMARY KEY,
    source_system varchar(100) NOT NULL,
    person_code varchar(100),
    login_name varchar(100) NOT NULL,
    display_name varchar(200) NOT NULL,
    email varchar(254),
    category varchar(32) NOT NULL,
    active tinyint(1) NOT NULL DEFAULT 0,
    deleted tinyint(1) NOT NULL DEFAULT 0,
    locked tinyint(1) NOT NULL DEFAULT 0,
    source_version bigint,
    source_digest varchar(64),
    state_version bigint NOT NULL DEFAULT 1,
    credential_epoch bigint NOT NULL DEFAULT 1,
    updated_at timestamp(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_uc_user_source_person (source_system, person_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE TABLE uc_external_identity (
    provider varchar(64) NOT NULL,
    identity_domain varchar(200) NOT NULL,
    external_id varchar(200) NOT NULL,
    user_id varchar(36) NOT NULL,
    union_id varchar(200),
    confirmed_at timestamp(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (provider, identity_domain, external_id),
    KEY idx_uc_external_identity_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE TABLE uc_org (
    id varchar(36) PRIMARY KEY,
    source_system varchar(100) NOT NULL,
    code varchar(100) NOT NULL,
    name varchar(200) NOT NULL,
    parent_code varchar(100),
    dimension varchar(100) NOT NULL,
    active tinyint(1) NOT NULL DEFAULT 0,
    deleted tinyint(1) NOT NULL DEFAULT 0,
    source_version bigint NOT NULL,
    source_digest varchar(64) NOT NULL,
    UNIQUE KEY uk_uc_org_source_code (source_system, code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE TABLE uc_user_org (
    user_id varchar(36) PRIMARY KEY,
    source_system varchar(100) NOT NULL,
    company_code varchar(100),
    department_code varchar(100)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
-- A transaction holds this row lock until COMMIT. Cursor order therefore
-- cannot skip a transaction which allocated an ID but committed later.
CREATE TABLE uc_change_clock (id int PRIMARY KEY, value bigint NOT NULL) ENGINE=InnoDB;
INSERT INTO uc_change_clock VALUES (1, 0);
CREATE TABLE uc_change (
    `cursor` bigint PRIMARY KEY,
    event_id varchar(36) NOT NULL,
    entity_type varchar(32) NOT NULL,
    entity_id varchar(36) NOT NULL,
    entity_version bigint NOT NULL,
    source_system varchar(100) NOT NULL,
    change_type varchar(32) NOT NULL,
    created_at timestamp(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_uc_change_event (event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE TABLE uc_admin (
    username varchar(100) PRIMARY KEY,
    password_hash varchar(200) NOT NULL,
    enabled tinyint(1) NOT NULL DEFAULT 1
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE TABLE uc_signing_key (
    id varchar(36) PRIMARY KEY,
    encrypted_jwk mediumtext NOT NULL,
    active tinyint(1) NOT NULL DEFAULT 0,
    created_at timestamp(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    -- Replaces the PostgreSQL partial unique index "(active) WHERE active":
    -- NULL for inactive rows (many allowed), 1 for the single active row.
    active_guard tinyint(1) GENERATED ALWAYS AS (IF(active, 1, NULL)) VIRTUAL,
    UNIQUE KEY uc_single_active_key (active_guard)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE TABLE uc_upstream_state (
    state_hash varchar(64) PRIMARY KEY,
    provider varchar(64) NOT NULL,
    session_hash varchar(64) NOT NULL,
    purpose varchar(20) NOT NULL,
    expires_at timestamp(6) NOT NULL,
    consumed tinyint(1) NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE TABLE uc_audit (
    id bigint NOT NULL AUTO_INCREMENT PRIMARY KEY,
    actor varchar(200) NOT NULL,
    action varchar(100) NOT NULL,
    target varchar(200) NOT NULL,
    result varchar(64) NOT NULL,
    created_at timestamp(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE TABLE uc_application_policy (
    client_id varchar(100) PRIMARY KEY,
    sources json NOT NULL,
    fields json NOT NULL,
    policy_version bigint NOT NULL DEFAULT 1
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
CREATE TABLE uc_snapshot (
    id varchar(36) PRIMARY KEY,
    client_id varchar(100) NOT NULL,
    policy_version bigint NOT NULL,
    baseline_cursor bigint NOT NULL,
    payload mediumtext NOT NULL,
    expires_at timestamp(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
-- Mutex rows emulating PostgreSQL transaction-scoped advisory locks:
-- INSERT ... ON DUPLICATE KEY UPDATE takes the row lock, SELECT ... FOR UPDATE
-- holds it until the surrounding transaction commits or rolls back.
CREATE TABLE uc_advisory_lock (
    lock_key varchar(150) PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
