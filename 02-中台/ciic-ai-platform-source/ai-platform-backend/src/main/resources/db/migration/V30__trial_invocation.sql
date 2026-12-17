ALTER TABLE trial_permission ADD COLUMN trial_gateway_revision_id VARCHAR(64);
ALTER TABLE trial_call_binding ADD COLUMN transport_state VARCHAR(32), ADD COLUMN transport_http_status INT;
CREATE TABLE trial_runtime_gate(id INT PRIMARY KEY);
INSERT INTO trial_runtime_gate(id) VALUES(1);
CREATE TABLE trial_execution_lease (
 call_id VARCHAR(64) PRIMARY KEY,
 user_id VARCHAR(64) NOT NULL,
 expires_at DATETIME(3) NOT NULL,
 INDEX trial_lease_user(user_id,expires_at)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
