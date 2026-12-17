-- The old HTTP+SSE protocol occupies the whole mount, not just the SSE GET path.
-- No existing exact path, operation claim, or previously issued grant is rewritten.
CREATE TABLE capability_mcp_mount_claim (
    path VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    capability_id VARCHAR(64) NOT NULL,
    KEY capability_mcp_mount_owner (capability_id)
);
