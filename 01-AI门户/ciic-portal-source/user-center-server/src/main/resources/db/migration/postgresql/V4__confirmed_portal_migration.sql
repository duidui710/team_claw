-- Evidence of a reviewed legacy binding, never queried by a business application at runtime.
CREATE TABLE uc_portal_migration (
    source_instance varchar(36) NOT NULL,
    source_user_id varchar(32) NOT NULL,
    user_id varchar(36) NOT NULL REFERENCES uc_user(id),
    evidence_hash varchar(64) NOT NULL,
    imported_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(source_instance,source_user_id)
);
