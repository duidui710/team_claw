-- Legacy links remain explicitly unresolved until confirmed against a live registry entry.
ALTER TABLE gateway_upstream_source
 ADD COLUMN native_target_digest CHAR(64) COLLATE utf8mb4_bin NULL,
 ADD COLUMN native_parent_uid VARCHAR(128) COLLATE utf8mb4_bin NULL,
 ADD COLUMN native_entry_scope VARCHAR(64) COLLATE utf8mb4_bin NULL,
 ADD COLUMN native_entry_version CHAR(64) COLLATE utf8mb4_bin NULL;
