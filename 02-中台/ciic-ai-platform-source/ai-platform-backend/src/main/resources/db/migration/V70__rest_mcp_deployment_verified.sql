-- Readiness evidence for continuing one frozen job. This is not public traffic admission (V69).
CREATE TABLE capability_rest_mcp_deployment_verified (
    job_id VARCHAR(64) NOT NULL,
    interface_id VARCHAR(64) NOT NULL,
    manifest_digest CHAR(64) NOT NULL,
    generation CHAR(64) NOT NULL,
    receipt_json JSON NOT NULL,
    verified_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (job_id, interface_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
