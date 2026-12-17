ALTER TABLE trial_execution_lease ADD COLUMN service_key_consumer VARCHAR(64);

CREATE TABLE upstream_service_key_change (
 upstream_id VARCHAR(64) PRIMARY KEY,
 id VARCHAR(64) NOT NULL UNIQUE,
 actor_id VARCHAR(64) NOT NULL,
 phase VARCHAR(16) NOT NULL,
 new_consumer VARCHAR(64) NOT NULL,
 encrypted_credential TEXT,
 targets JSON NOT NULL,
 error_code VARCHAR(64),
 next_run_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX service_key_work (phase,next_run_at)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
