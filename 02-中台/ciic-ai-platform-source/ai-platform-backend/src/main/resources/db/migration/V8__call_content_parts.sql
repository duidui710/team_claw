ALTER TABLE call_record ADD COLUMN declared_capture_state VARCHAR(32), ADD COLUMN last_event_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), ADD COLUMN final_received BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE call_record SET final_received=(status<>'IN_PROGRESS');
CREATE TABLE call_content (
 call_id VARCHAR(64) NOT NULL, content_id VARCHAR(64) NOT NULL,
 kind VARCHAR(16) NOT NULL, location VARCHAR(32) NOT NULL, media_type VARCHAR(128) NOT NULL,
 expected_chunks INT NULL, expected_bytes BIGINT NULL, expected_sha256 CHAR(64) NULL,
 state VARCHAR(16) NOT NULL DEFAULT 'COLLECTING', expires_at TIMESTAMP(6) NOT NULL,
 PRIMARY KEY(call_id,content_id), INDEX content_expiry(expires_at,state)
);
CREATE TABLE call_content_chunk (
 call_id VARCHAR(64) NOT NULL, content_id VARCHAR(64) NOT NULL, sequence_no INT NOT NULL,
 byte_count INT NOT NULL, sha256 CHAR(64) NOT NULL, encrypted_value MEDIUMTEXT NOT NULL,
 PRIMARY KEY(call_id,content_id,sequence_no)
);
