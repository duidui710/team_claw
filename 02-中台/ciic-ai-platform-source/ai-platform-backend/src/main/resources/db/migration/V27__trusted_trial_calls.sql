CREATE TABLE trial_call_binding (
 call_id VARCHAR(64) PRIMARY KEY,
 permission_id VARCHAR(64) NOT NULL UNIQUE,
 user_id VARCHAR(64) NOT NULL,
 capability_id VARCHAR(64) NOT NULL,
 interface_id VARCHAR(64) NOT NULL,
 revision_id VARCHAR(64) NOT NULL,
 started_at DATETIME(3) NOT NULL
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE INDEX call_trial_user ON call_record(source,user_id,started_at,call_id);
