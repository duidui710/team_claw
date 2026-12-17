CREATE TABLE uc_authentication_policy (
    id int PRIMARY KEY,
    authentication_mode varchar(32) NOT NULL,
    configuration_hash varchar(64) NOT NULL,
    generation bigint NOT NULL,
    updated_at timestamp(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
INSERT INTO uc_authentication_policy(id,authentication_mode,configuration_hash,generation)
VALUES (1,'uninitialized','',0);
ALTER TABLE uc_upstream_state ADD COLUMN authentication_generation bigint NOT NULL DEFAULT 0;
