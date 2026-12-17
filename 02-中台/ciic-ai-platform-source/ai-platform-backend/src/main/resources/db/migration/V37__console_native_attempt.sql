CREATE TABLE console_native_attempt (
 id VARCHAR(64) PRIMARY KEY,
 actor_id VARCHAR(64) NOT NULL,
 route_name VARCHAR(253) NOT NULL,
 request_digest VARCHAR(64) NOT NULL,
 state VARCHAR(24) NOT NULL,
 encrypted_before MEDIUMTEXT NOT NULL,
 encrypted_desired MEDIUMTEXT NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);
