-- Keep published V74 byte-for-byte compatible with existing production history.
-- Apply the timestamp-default fix here instead. Existing installations whose
-- shedlock table was already corrected need no DDL or lock-row rewrite.
SET @shedlock_correct_columns := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'shedlock'
      AND COLUMN_NAME IN ('lock_until', 'locked_at')
      AND COLUMN_TYPE = 'timestamp(3)' AND IS_NULLABLE = 'NO'
      AND LOWER(COLUMN_DEFAULT) = 'current_timestamp(3)'
      AND LOWER(EXTRA) NOT LIKE '%on update%'
);
SET @shedlock_defaults_ddl := IF(@shedlock_correct_columns = 2, 'SELECT 1',
    'ALTER TABLE shedlock MODIFY COLUMN lock_until TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), MODIFY COLUMN locked_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)');
PREPARE shedlock_defaults_stmt FROM @shedlock_defaults_ddl;
EXECUTE shedlock_defaults_stmt;
DEALLOCATE PREPARE shedlock_defaults_stmt;
