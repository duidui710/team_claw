-- Formal REST-to-MCP formatter only. No backfill: a later GET cannot prove an
-- older conditional write succeeded or that its contents belong to that worker.
ALTER TABLE capability_native_step
 ADD COLUMN rest_formatter_put_version VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin;
