CREATE TABLE upstream_version_family (
 upstream_id VARCHAR(64) COLLATE utf8mb4_bin PRIMARY KEY,
 root_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
 version_number BIGINT NOT NULL,
 created_by VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY resource_version(root_id,version_number)
);
CREATE TABLE product_decision_note (
 id VARCHAR(64) COLLATE utf8mb4_bin PRIMARY KEY,
 resource_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
 kind VARCHAR(32) NOT NULL,
 actor_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
 approved BOOLEAN NOT NULL,
 reason VARCHAR(1000) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX decision_resource(resource_id,created_at,id)
);
CREATE INDEX call_capability_time ON call_record(capability_id,started_at,call_id);
