CREATE TABLE sample_user (
    id varchar(36) PRIMARY KEY,
    center_user_id varchar(36) NOT NULL UNIQUE,
    role varchar(20) NOT NULL CHECK (role IN ('USER','ADMIN')),
    enabled boolean NOT NULL DEFAULT true
);
CREATE TABLE sample_authorized_client (
    registration_id varchar(100) NOT NULL,
    principal_name varchar(100) NOT NULL,
    encrypted_tokens text NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (registration_id,principal_name)
);
CREATE TABLE sample_sync_state (
    id integer PRIMARY KEY CHECK (id=1),
    cursor varchar(100),
    last_success timestamptz,
    last_error varchar(100)
);
INSERT INTO sample_sync_state(id) VALUES (1);
CREATE TABLE sample_directory (
    kind varchar(10) NOT NULL,
    id varchar(36) NOT NULL,
    version bigint NOT NULL,
    payload jsonb NOT NULL,
    PRIMARY KEY(kind,id)
);
CREATE TABLE sample_consumed_event (
    event_id varchar(36) PRIMARY KEY,
    cursor bigint NOT NULL
);
