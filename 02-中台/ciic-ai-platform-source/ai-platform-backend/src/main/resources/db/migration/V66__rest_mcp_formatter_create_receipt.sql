-- A second write to a newly installed formatter must not adopt administrator changes.
ALTER TABLE capability_native_step
 ADD COLUMN rest_formatter_create_version VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin;
