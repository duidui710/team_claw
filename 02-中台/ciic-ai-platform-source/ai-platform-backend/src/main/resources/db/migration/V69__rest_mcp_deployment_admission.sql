-- Runtime fence for the independent REST MCP owner. The market will write this only in the same
-- transaction that commits the corresponding stable native route and active market revision.
CREATE TABLE capability_rest_mcp_deployment_admission (
    capability_id VARCHAR(64) NOT NULL,
    interface_id VARCHAR(64) NOT NULL,
    job_id VARCHAR(64) NOT NULL,
    manifest_digest CHAR(64) NOT NULL,
    generation CHAR(64) NOT NULL,
    PRIMARY KEY (capability_id, interface_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
