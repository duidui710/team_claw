-- Internal verification only. No Application, credential, or capability grant is created.
CREATE TABLE legacy_mcp_release_probe_permit (
    job_id VARCHAR(64) PRIMARY KEY,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    lease_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    binding_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_at DATETIME(6) NOT NULL
);
