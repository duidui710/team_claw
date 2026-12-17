SELECT DATABASE();
SELECT installed_rank,version,script,checksum,success FROM mateclaw_prod.flyway_schema_history ORDER BY installed_rank DESC LIMIT 20;
SELECT table_name,column_name,column_type,is_nullable FROM information_schema.columns WHERE table_schema='mateclaw_prod' AND table_name IN ('mate_center_sync_state','mate_center_consumed_event') AND column_name IN ('cursor','sync_cursor');
SELECT table_name FROM information_schema.tables WHERE table_schema='mateclaw_prod' AND (table_name LIKE 'uc\_%' OR table_name='UC_SESSION');
