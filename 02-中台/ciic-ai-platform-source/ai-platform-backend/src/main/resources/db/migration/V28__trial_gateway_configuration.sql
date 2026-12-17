CREATE TABLE trial_gateway_revision (
 id VARCHAR(64) PRIMARY KEY,
 capability_id VARCHAR(64) NOT NULL,
 interface_id VARCHAR(64) NOT NULL,
 capability_revision_id VARCHAR(64) NOT NULL,
 policy_version BIGINT NOT NULL,
 snapshot_json JSON NOT NULL,
 configuration_digest CHAR(64) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX trial_gateway_history(interface_id,created_at,id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE interface_trial_gateway (
 interface_id VARCHAR(64) PRIMARY KEY,
 capability_id VARCHAR(64) NOT NULL,
 current_revision_id VARCHAR(64) NOT NULL
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
