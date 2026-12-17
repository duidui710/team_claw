ALTER TABLE capture_plan_operation ADD COLUMN desired_spec_json JSON,
 ADD COLUMN desired_spec_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
 ADD COLUMN native_uid VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin;
