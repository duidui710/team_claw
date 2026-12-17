CREATE TABLE application_member (
    app_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    user_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(app_id,user_id), INDEX member_user(user_id,app_id)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
-- body_permission is retained for migration compatibility, but no longer grants access.
