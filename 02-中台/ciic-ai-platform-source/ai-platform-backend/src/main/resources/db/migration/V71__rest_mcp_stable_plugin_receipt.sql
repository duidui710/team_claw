-- Versioned compare-and-swap receipt for promotion of a release's private plugin batch.
ALTER TABLE capability_native_step
    ADD COLUMN rest_mcp_stable_base_version VARCHAR(128) NULL,
    ADD COLUMN rest_mcp_stable_write_version VARCHAR(128) NULL;
