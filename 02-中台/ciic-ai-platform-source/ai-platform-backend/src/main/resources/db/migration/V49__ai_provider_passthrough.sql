ALTER TABLE gateway_upstream_source
 ADD COLUMN ai_provider VARCHAR(50) COLLATE utf8mb4_bin NULL,
 ADD COLUMN ai_address_mode VARCHAR(8) NULL,
 ADD COLUMN ai_address_path VARCHAR(1024) NULL,
 ADD UNIQUE INDEX source_ai_provider (ai_provider);
