CREATE TABLE capability_rest_mcp_stage_intent (
    job_id VARCHAR(64) NOT NULL,
    interface_id VARCHAR(64) NOT NULL,
    intent_digest CHAR(64) NOT NULL,
    PRIMARY KEY (job_id, interface_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
