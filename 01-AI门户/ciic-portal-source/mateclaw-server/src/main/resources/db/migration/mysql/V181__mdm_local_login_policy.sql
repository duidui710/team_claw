-- MySQL/PolarDB-X DDL can survive a failed migration. On an approved retry,
-- keep existing columns instead of failing with Duplicate column name.
-- This does NOT repair Flyway history or suppress migration errors.
SET @mdm_column_count := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'mate_user' AND COLUMN_NAME = 'must_change_password');
SET @mdm_ddl := IF(@mdm_column_count = 0, 'ALTER TABLE mate_user ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE', 'SELECT 1');
PREPARE mdm_stmt FROM @mdm_ddl;
EXECUTE mdm_stmt;
DEALLOCATE PREPARE mdm_stmt;

SET @mdm_column_count := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'mate_user' AND COLUMN_NAME = 'mdm_person_code');
SET @mdm_ddl := IF(@mdm_column_count = 0, 'ALTER TABLE mate_user ADD COLUMN mdm_person_code VARCHAR(128) NULL', 'SELECT 1');
PREPARE mdm_stmt FROM @mdm_ddl;
EXECUTE mdm_stmt;
DEALLOCATE PREPARE mdm_stmt;

UPDATE mate_user u
JOIN (
    -- Match the existing portal username uniqueness semantics, including
    -- GROUP BY, not just the join. Snapshot tables may inherit 0900_ai_ci.
    SELECT username COLLATE utf8mb4_unicode_ci AS username, MIN(code) AS code
    FROM mate_mdm_person
    GROUP BY username COLLATE utf8mb4_unicode_ci
    HAVING COUNT(*) = 1
) p ON p.username COLLATE utf8mb4_unicode_ci = u.username COLLATE utf8mb4_unicode_ci
SET u.mdm_person_code = p.code
WHERE u.mdm_person_code IS NULL;

UPDATE mate_user SET must_change_password = TRUE WHERE mdm_person_code IS NOT NULL;

SET @mdm_index_count := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'mate_user' AND INDEX_NAME = 'uk_mate_user_mdm_person_code');
SET @mdm_ddl := IF(@mdm_index_count = 0, 'CREATE UNIQUE INDEX uk_mate_user_mdm_person_code ON mate_user (mdm_person_code)', 'SELECT 1');
PREPARE mdm_stmt FROM @mdm_ddl;
EXECUTE mdm_stmt;
DEALLOCATE PREPARE mdm_stmt;
