CREATE TABLE organization_projection_state (
 id INT PRIMARY KEY, source VARCHAR(64), version BIGINT NOT NULL DEFAULT 0,
 snapshot_digest CHAR(64), synced_at TIMESTAMP(6), CHECK(id=1)
);
INSERT INTO organization_projection_state(id) VALUES(1);
CREATE TABLE organization_projection (
 id VARCHAR(64) PRIMARY KEY, external_id VARCHAR(128) NOT NULL UNIQUE,
 parent_id VARCHAR(64), name VARCHAR(128) NOT NULL, active BOOLEAN NOT NULL,
 INDEX organization_parent(parent_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE organization_ancestor (
 ancestor_id VARCHAR(64) NOT NULL, descendant_id VARCHAR(64) NOT NULL,
 PRIMARY KEY(ancestor_id,descendant_id), INDEX organization_descendant(descendant_id,ancestor_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE user_organization (
 user_id VARCHAR(64) PRIMARY KEY, organization_id VARCHAR(64) NOT NULL,
 INDEX organization_users(organization_id,user_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE external_identity_mapping (
 provider VARCHAR(64) NOT NULL, subject VARCHAR(255) NOT NULL, user_id VARCHAR(64) NOT NULL,
 PRIMARY KEY(provider,subject), INDEX identity_user(user_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TABLE capability_visible_organization (
 capability_id VARCHAR(64) NOT NULL, organization_id VARCHAR(64) NOT NULL,
 PRIMARY KEY(capability_id,organization_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
