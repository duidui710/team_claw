CREATE TABLE console_route_options (
 revision_id VARCHAR(64) NOT NULL,
 interface_id VARCHAR(64) NOT NULL,
 encrypted_document LONGTEXT NOT NULL,
 PRIMARY KEY(revision_id,interface_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
