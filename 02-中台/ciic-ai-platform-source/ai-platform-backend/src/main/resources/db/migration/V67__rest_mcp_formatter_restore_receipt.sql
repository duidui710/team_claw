-- Keep reverse and forward conditional PUT receipts separate. Do not backfill from live state.
ALTER TABLE capability_native_step
 ADD COLUMN rest_formatter_restore_version VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin;
