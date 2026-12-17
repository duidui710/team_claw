CREATE TABLE uc_authentication_policy (
    id integer PRIMARY KEY CHECK (id=1),
    authentication_mode varchar(32) NOT NULL,
    configuration_hash varchar(64) NOT NULL,
    generation bigint NOT NULL CHECK (generation>=0),
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO uc_authentication_policy(id,authentication_mode,configuration_hash,generation)
VALUES (1,'uninitialized','',0);
ALTER TABLE uc_upstream_state ADD COLUMN authentication_generation bigint NOT NULL DEFAULT 0;
