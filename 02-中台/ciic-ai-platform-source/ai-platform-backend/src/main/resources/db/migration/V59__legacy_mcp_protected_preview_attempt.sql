-- A worker crash cannot be distinguished from completion with lost stream evidence.
-- Reserve only one protected preview dialogue per release; never store its bearer or session URLs.
ALTER TABLE capability_job ADD COLUMN legacy_mcp_probe_attempt VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL;
