CREATE TABLE capability_publication_capture_check (
    call_id VARCHAR(64) PRIMARY KEY,
    job_id VARCHAR(64) NOT NULL,
    capability_id VARCHAR(64) NOT NULL,
    interface_id VARCHAR(64) NOT NULL,
    revision_id VARCHAR(64) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    received BOOLEAN NOT NULL DEFAULT FALSE,
    INDEX publication_capture_expiry (expires_at),
    INDEX publication_capture_job (job_id, interface_id)
);
