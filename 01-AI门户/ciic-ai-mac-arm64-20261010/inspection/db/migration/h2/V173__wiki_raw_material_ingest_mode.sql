ALTER TABLE mate_wiki_raw_material
    ADD COLUMN IF NOT EXISTS ingest_mode VARCHAR(16);
