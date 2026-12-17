-- Keep the original independent target with the reserved preview attempt, even across executor restart.
ALTER TABLE capability_job
 ADD COLUMN legacy_mcp_probe_owner_epoch CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 ADD COLUMN legacy_mcp_probe_target_generation CHAR(39) CHARACTER SET ascii COLLATE ascii_bin NULL;
