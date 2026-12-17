ALTER TABLE call_content_chunk
 MODIFY encrypted_value MEDIUMTEXT NULL,
 ADD COLUMN storage_backend VARCHAR(16) NOT NULL DEFAULT 'SQL',
 ADD COLUMN object_key VARCHAR(160) NULL,
 ADD COLUMN upload_state VARCHAR(16) NOT NULL DEFAULT 'LOCAL',
 ADD COLUMN upload_attempts INT NOT NULL DEFAULT 0,
 ADD COLUMN next_upload_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 ADD INDEX content_upload_queue(storage_backend,upload_state,next_upload_at);
CREATE TABLE content_storage_budget (id INT PRIMARY KEY);
INSERT INTO content_storage_budget(id) VALUES(1);
