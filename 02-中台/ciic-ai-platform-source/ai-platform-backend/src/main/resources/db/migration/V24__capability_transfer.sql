CREATE TABLE capability_transfer (
 id VARCHAR(64) PRIMARY KEY, capability_id VARCHAR(64) NOT NULL, actor_id VARCHAR(64) NOT NULL,
 idempotency_key VARCHAR(128) NOT NULL, request_digest CHAR(64) NOT NULL,
 previous_owner_id VARCHAR(64) NOT NULL, new_owner_id VARCHAR(64) NOT NULL,
 result_version BIGINT NOT NULL, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY capability_transfer_command(capability_id,actor_id,idempotency_key)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE capability_upstream_permission (
 capability_id VARCHAR(64) NOT NULL, upstream_id VARCHAR(64) NOT NULL,
 PRIMARY KEY(capability_id,upstream_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
