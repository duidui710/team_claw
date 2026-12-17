-- Private, read-only enrollment for the deployer. Not a deployment receipt or traffic admission.
CREATE TABLE capability_rest_mcp_deployment_request (
    job_id VARCHAR(64) PRIMARY KEY,
    manifest_json JSON NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
