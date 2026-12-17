CREATE TABLE interface_trial_policy (
 interface_id VARCHAR(64) PRIMARY KEY,
 capability_id VARCHAR(64) NOT NULL,
 revision_id VARCHAR(64) NOT NULL,
 enabled BOOLEAN NOT NULL DEFAULT FALSE,
 side_effect BOOLEAN NOT NULL DEFAULT FALSE,
 ttl_seconds INT NOT NULL,
 max_request_bytes INT NOT NULL,
 version BIGINT NOT NULL DEFAULT 1,
 INDEX trial_policy_capability(capability_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE trial_permission (
 id VARCHAR(64) PRIMARY KEY,
 user_id VARCHAR(64) NOT NULL,
 capability_id VARCHAR(64) NOT NULL,
 interface_id VARCHAR(64) NOT NULL,
 revision_id VARCHAR(64) NOT NULL,
 policy_version BIGINT NOT NULL,
 max_request_bytes INT NOT NULL,
 expires_at DATETIME(3) NOT NULL,
 state VARCHAR(16) NOT NULL DEFAULT 'ISSUED',
 consumed_at DATETIME(3),
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX trial_user_pending(user_id,capability_id,state,expires_at)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
