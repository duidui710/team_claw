CREATE TABLE uc_user (
    id varchar(36) PRIMARY KEY,
    source_system varchar(100) NOT NULL,
    person_code varchar(100),
    login_name varchar(100) NOT NULL,
    display_name varchar(200) NOT NULL,
    email varchar(254),
    category varchar(32) NOT NULL CHECK (category IN ('TEST', 'EMPLOYEE', 'SERVICE')),
    active boolean NOT NULL DEFAULT false,
    deleted boolean NOT NULL DEFAULT false,
    locked boolean NOT NULL DEFAULT false,
    source_version bigint CHECK (source_version >= 0),
    source_digest varchar(64),
    state_version bigint NOT NULL DEFAULT 1,
    credential_epoch bigint NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (source_system, person_code)
);
CREATE TABLE uc_external_identity (
    provider varchar(64) NOT NULL,
    identity_domain varchar(200) NOT NULL,
    external_id varchar(200) NOT NULL,
    user_id varchar(36) NOT NULL REFERENCES uc_user(id),
    union_id varchar(200),
    confirmed_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (provider, identity_domain, external_id)
);
CREATE INDEX uc_external_identity_user ON uc_external_identity(user_id);
CREATE TABLE uc_org (
    id varchar(36) PRIMARY KEY,
    source_system varchar(100) NOT NULL,
    code varchar(100) NOT NULL,
    name varchar(200) NOT NULL,
    parent_code varchar(100),
    dimension varchar(100) NOT NULL,
    active boolean NOT NULL,
    deleted boolean NOT NULL,
    source_version bigint NOT NULL CHECK (source_version >= 0),
    source_digest varchar(64) NOT NULL,
    UNIQUE (source_system, code)
);
CREATE TABLE uc_user_org (
    user_id varchar(36) PRIMARY KEY REFERENCES uc_user(id),
    source_system varchar(100) NOT NULL,
    company_code varchar(100),
    department_code varchar(100)
);
-- A transaction holds this row lock until COMMIT. Cursor order therefore
-- cannot skip a transaction which allocated an ID but committed later.
CREATE TABLE uc_change_clock (id integer PRIMARY KEY CHECK (id = 1), value bigint NOT NULL);
INSERT INTO uc_change_clock VALUES (1, 0);
CREATE TABLE uc_change (
    cursor bigint PRIMARY KEY,
    event_id varchar(36) NOT NULL UNIQUE,
    entity_type varchar(32) NOT NULL,
    entity_id varchar(36) NOT NULL,
    entity_version bigint NOT NULL,
    source_system varchar(100) NOT NULL,
    change_type varchar(32) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE uc_admin (
    username varchar(100) PRIMARY KEY,
    password_hash varchar(200) NOT NULL,
    enabled boolean NOT NULL DEFAULT true
);
CREATE TABLE uc_signing_key (
    id varchar(36) PRIMARY KEY,
    encrypted_jwk text NOT NULL,
    active boolean NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX uc_single_active_key ON uc_signing_key (active) WHERE active;
CREATE TABLE uc_upstream_state (
    state_hash varchar(64) PRIMARY KEY,
    provider varchar(64) NOT NULL,
    session_hash varchar(64) NOT NULL,
    purpose varchar(20) NOT NULL,
    expires_at timestamptz NOT NULL,
    consumed boolean NOT NULL DEFAULT false
);
CREATE TABLE uc_audit (
    id bigserial PRIMARY KEY,
    actor varchar(200) NOT NULL,
    action varchar(100) NOT NULL,
    target varchar(200) NOT NULL,
    result varchar(64) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE uc_application_policy (
    client_id varchar(100) PRIMARY KEY,
    sources text[] NOT NULL DEFAULT '{}',
    fields text[] NOT NULL DEFAULT ARRAY['id', 'displayName'],
    policy_version bigint NOT NULL DEFAULT 1
);
CREATE TABLE uc_snapshot (
    id varchar(36) PRIMARY KEY,
    client_id varchar(100) NOT NULL,
    policy_version bigint NOT NULL,
    baseline_cursor bigint NOT NULL,
    payload jsonb NOT NULL,
    expires_at timestamptz NOT NULL
);
