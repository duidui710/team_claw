-- Old name-only owners are not automatically claimed against a live cluster.
ALTER TABLE gateway_source_owner
 ADD COLUMN native_parent_uid VARCHAR(128) COLLATE utf8mb4_bin NULL,
 ADD COLUMN native_entry_version CHAR(64) COLLATE utf8mb4_bin NULL;
