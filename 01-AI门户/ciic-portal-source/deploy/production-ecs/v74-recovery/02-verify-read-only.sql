SELECT DATABASE(), @@sql_mode, @@explicit_defaults_for_timestamp;

SELECT installed_rank, version, description, script, checksum, success
FROM mateclaw_prod.flyway_schema_history
WHERE version = '74';

SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, EXTRA
FROM information_schema.columns
WHERE table_schema = 'mateclaw_prod' AND table_name = 'shedlock'
ORDER BY ORDINAL_POSITION;

SELECT INDEX_NAME, NON_UNIQUE, SEQ_IN_INDEX, COLUMN_NAME
FROM information_schema.statistics
WHERE table_schema = 'mateclaw_prod' AND table_name = 'shedlock'
ORDER BY INDEX_NAME, SEQ_IN_INDEX;
