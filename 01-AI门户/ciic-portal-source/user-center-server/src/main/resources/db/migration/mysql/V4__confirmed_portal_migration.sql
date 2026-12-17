-- Evidence of a reviewed legacy binding, never queried by a business application at runtime.
CREATE TABLE uc_portal_migration (
    source_instance varchar(36) NOT NULL,
    source_user_id varchar(32) NOT NULL,
    user_id varchar(36) NOT NULL,
    evidence_hash varchar(64) NOT NULL,
    imported_at timestamp(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(source_instance, source_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
