CREATE TABLE call_usage_fact (
 call_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
 event_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
 fact_json JSON NOT NULL, digest CHAR(64) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 PRIMARY KEY(call_id,event_id)
);
