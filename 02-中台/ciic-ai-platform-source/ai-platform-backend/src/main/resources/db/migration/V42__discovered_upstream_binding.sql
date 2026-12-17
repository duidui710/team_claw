ALTER TABLE gateway_upstream_source
 ADD COLUMN native_service_name VARCHAR(253) CHARACTER SET ascii COLLATE ascii_bin NULL,
 ADD INDEX discovered_upstream(native_service_name);
