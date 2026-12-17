CREATE TABLE upstream_retirement (
 upstream_id VARCHAR(64) COLLATE utf8mb4_bin PRIMARY KEY,
 retired_by VARCHAR(64) NOT NULL,
 reason VARCHAR(1000) NOT NULL,
 retired_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);

CREATE TABLE gateway_upstream_source (
 upstream_id VARCHAR(64) COLLATE utf8mb4_bin PRIMARY KEY,
 source_name VARCHAR(63) COLLATE utf8mb4_bin NOT NULL,
 created_by VARCHAR(64) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX source_upstreams(source_name)
);

CREATE TABLE gateway_source_runtime (
 resource_key VARCHAR(200) COLLATE utf8mb4_bin PRIMARY KEY,
 source_name VARCHAR(63) COLLATE utf8mb4_bin NOT NULL,
 encrypted_configuration MEDIUMTEXT NOT NULL,
 updated_by VARCHAR(64) NOT NULL,
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
);

CREATE TABLE gateway_source_owner (
 source_name VARCHAR(63) COLLATE utf8mb4_bin PRIMARY KEY,
 owner_id VARCHAR(64) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);
