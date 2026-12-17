-- V180: Add org_code to mate_user and mate_workspace for MDM-driven linkage.
-- MySQL does not support ADD COLUMN IF NOT EXISTS; use INFORMATION_SCHEMA guard.

-- mate_user.org_code
SET @c := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'mate_user' AND COLUMN_NAME = 'org_code');
SET @s := IF(@c = 0, 'ALTER TABLE mate_user ADD COLUMN org_code VARCHAR(100)', 'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @i := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'mate_user' AND INDEX_NAME = 'idx_user_org_code');
SET @s := IF(@i = 0, 'CREATE INDEX idx_user_org_code ON mate_user(org_code)', 'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- mate_workspace.org_code
SET @c := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'mate_workspace' AND COLUMN_NAME = 'org_code');
SET @s := IF(@c = 0, 'ALTER TABLE mate_workspace ADD COLUMN org_code VARCHAR(100)', 'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @i := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'mate_workspace' AND INDEX_NAME = 'idx_workspace_org_code');
SET @s := IF(@i = 0, 'CREATE INDEX idx_workspace_org_code ON mate_workspace(org_code)', 'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;
