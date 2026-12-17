ALTER TABLE mate_wiki_raw_material
    ADD COLUMN IF NOT EXISTS ingest_mode VARCHAR(16);

COMMENT ON COLUMN mate_wiki_raw_material.ingest_mode IS
    'Per-material ingest mode: standard or wiki; NULL keeps legacy KB setting';
