CREATE UNIQUE INDEX uq_registered_client_client_id ON oauth2_registered_client(client_id);
CREATE TABLE uc_client_lifecycle (
    registered_client_id varchar(100) PRIMARY KEY REFERENCES oauth2_registered_client(id),
    enabled boolean NOT NULL DEFAULT true,
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO uc_client_lifecycle(registered_client_id) SELECT id FROM oauth2_registered_client;
-- Existing encrypted authorizations have no client generation and fail closed.
-- Their ciphertext and token indexes remain available for retention/audit.
