CREATE TABLE upstream (
 id VARCHAR(64) PRIMARY KEY, owner_id VARCHAR(64) NOT NULL, name VARCHAR(100) NOT NULL,
 host VARCHAR(253) NOT NULL, port INT NOT NULL, scheme VARCHAR(8) NOT NULL,
 auth_mode VARCHAR(32) NOT NULL, encrypted_credential TEXT,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE capability (
 id VARCHAR(64) PRIMARY KEY, owner_id VARCHAR(64) NOT NULL, name VARCHAR(100) NOT NULL,
 type VARCHAR(32) NOT NULL, visibility VARCHAR(16) NOT NULL, status VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
 health_state VARCHAR(32) NOT NULL DEFAULT 'UNKNOWN', active_revision_id VARCHAR(64),
 first_review_approved BOOLEAN NOT NULL DEFAULT FALSE, version BIGINT NOT NULL DEFAULT 1,
 active_operation_id VARCHAR(64), created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX capability_owner(owner_id,created_at,id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE interface_definition (
 id VARCHAR(64) PRIMARY KEY, capability_id VARCHAR(64) NOT NULL, stable_key VARCHAR(64) NOT NULL,
 UNIQUE KEY interface_identity(capability_id,stable_key)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE capability_revision (
 id VARCHAR(64) PRIMARY KEY, capability_id VARCHAR(64) NOT NULL, number BIGINT NOT NULL,
 state VARCHAR(32) NOT NULL DEFAULT 'DRAFT', version BIGINT NOT NULL DEFAULT 1,
 snapshot_json JSON NOT NULL, config_digest CHAR(64), review_state VARCHAR(16) NOT NULL DEFAULT 'NONE',
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY revision_number(capability_id,number)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE capability_command (
 actor_id VARCHAR(64) NOT NULL, route_key VARCHAR(200) NOT NULL, idempotency_key VARCHAR(128) NOT NULL,
 request_digest CHAR(64) NOT NULL, result_id VARCHAR(64) NOT NULL,
 PRIMARY KEY(actor_id,route_key,idempotency_key)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE capability_job (
 id VARCHAR(64) PRIMARY KEY, capability_id VARCHAR(64) NOT NULL, actor_id VARCHAR(64) NOT NULL,
 kind VARCHAR(32) NOT NULL, revision_id VARCHAR(64), previous_revision_id VARCHAR(64),
 state VARCHAR(32) NOT NULL DEFAULT 'ACCEPTED', phase VARCHAR(32) NOT NULL DEFAULT 'PREPARE',
 encrypted_context LONGTEXT, error_code VARCHAR(64), lease_token VARCHAR(64), lease_until TIMESTAMP(6),
 next_run_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), attempts INT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX capability_job_work(state,next_run_at)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE capability_native_step (
 job_id VARCHAR(64) NOT NULL, step_key VARCHAR(200) NOT NULL, resource_uid VARCHAR(64),
 baseline_digest CHAR(64) NOT NULL, desired_digest CHAR(64) NOT NULL,
 encrypted_baseline LONGTEXT, encrypted_target LONGTEXT NOT NULL, state VARCHAR(32) NOT NULL DEFAULT 'PLANNED',
 PRIMARY KEY(job_id,step_key)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE capability_grant (
 id VARCHAR(64) PRIMARY KEY, app_id VARCHAR(64) NOT NULL, capability_id VARCHAR(64) NOT NULL,
 scope_json JSON NOT NULL, state VARCHAR(32) NOT NULL DEFAULT 'REQUESTED',
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX capability_grant_scope(capability_id,state,app_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE capability_path_claim (
 path VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 capability_id VARCHAR(64) NOT NULL
);

CREATE TABLE capability_native_binding (
 capability_id VARCHAR(64) NOT NULL, resource_path VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 resource_uid VARCHAR(64), spec_digest CHAR(64) NOT NULL,
 PRIMARY KEY(capability_id,resource_path)
);
