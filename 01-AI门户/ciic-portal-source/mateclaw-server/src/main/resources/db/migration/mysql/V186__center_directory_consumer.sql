ALTER TABLE mate_center_authorized_client ADD COLUMN center_user_id VARCHAR(36);
ALTER TABLE mate_center_authorized_client ADD COLUMN credential_epoch BIGINT;
CREATE INDEX mate_center_client_identity ON mate_center_authorized_client(center_user_id);
CREATE TABLE mate_center_sync_state (
    id INTEGER NOT NULL PRIMARY KEY,
    `cursor` VARCHAR(100),
    last_success TIMESTAMP,
    last_error VARCHAR(100)
);
INSERT INTO mate_center_sync_state(id) VALUES (1);
CREATE TABLE mate_center_directory (
    kind VARCHAR(10) NOT NULL,
    id VARCHAR(36) NOT NULL,
    version BIGINT NOT NULL,
    payload LONGTEXT NOT NULL,
    PRIMARY KEY(kind,id)
);
CREATE TABLE mate_center_consumed_event (
    event_id VARCHAR(36) NOT NULL PRIMARY KEY,
    `cursor` BIGINT NOT NULL
);
