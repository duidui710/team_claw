ALTER TABLE mate_wiki_raw_material
    ADD COLUMN ingest_mode VARCHAR(16) NULL COMMENT 'Per-material ingest mode: standard or wiki; NULL keeps legacy KB setting';
