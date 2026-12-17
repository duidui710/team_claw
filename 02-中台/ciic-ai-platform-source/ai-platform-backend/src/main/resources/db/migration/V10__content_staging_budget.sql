ALTER TABLE content_storage_budget ADD COLUMN pending_bytes BIGINT NOT NULL DEFAULT 0;
UPDATE content_storage_budget SET pending_bytes=(SELECT COALESCE(SUM(byte_count),0) FROM call_content_chunk WHERE storage_backend='OSS' AND encrypted_value IS NOT NULL) WHERE id=1;
