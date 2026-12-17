CREATE UNIQUE INDEX uq_registered_client_client_id ON oauth2_registered_client(client_id);
CREATE TABLE uc_client_lifecycle (
    registered_client_id varchar(100) PRIMARY KEY,
    enabled tinyint(1) NOT NULL DEFAULT 1,
    version bigint NOT NULL DEFAULT 1,
    updated_at timestamp(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
INSERT INTO uc_client_lifecycle(registered_client_id) SELECT id FROM oauth2_registered_client;
-- Existing encrypted authorizations have no client generation and fail closed.
-- Their ciphertext and token indexes remain available for retention/audit.
