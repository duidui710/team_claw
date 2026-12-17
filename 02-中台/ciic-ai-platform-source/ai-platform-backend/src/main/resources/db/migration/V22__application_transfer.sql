CREATE TABLE application_transfer (
 id VARCHAR(64) PRIMARY KEY, app_id VARCHAR(64) NOT NULL, actor_id VARCHAR(64) NOT NULL,
 idempotency_key VARCHAR(128) NOT NULL, request_digest CHAR(64) NOT NULL,
 previous_owner_id VARCHAR(64) NOT NULL, new_owner_id VARCHAR(64) NOT NULL,
 result_version BIGINT NOT NULL, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY application_transfer_command(app_id,actor_id,idempotency_key)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
