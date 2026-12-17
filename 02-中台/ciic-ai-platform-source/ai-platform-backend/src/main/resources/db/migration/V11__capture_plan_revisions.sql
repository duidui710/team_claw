CREATE TABLE capture_plan_revision (
 id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 actor_id VARCHAR(64) NOT NULL,
 idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 configuration_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 snapshot_json JSON NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY capture_revision_dedupe(actor_id,idempotency_key)
);
CREATE TABLE capture_plan_operation (
 id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 revision_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 state VARCHAR(32) NOT NULL DEFAULT 'WAITING_FOR_ADAPTER',
 version BIGINT NOT NULL DEFAULT 1,
 baseline_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
 observed_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
 error_code VARCHAR(64),
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY capture_operation_revision(revision_id)
);
