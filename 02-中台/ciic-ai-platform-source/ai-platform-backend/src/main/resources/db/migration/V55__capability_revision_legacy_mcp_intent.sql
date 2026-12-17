-- Internal, sealed publication intent. Existing exact-path snapshots and their digests are unchanged.
ALTER TABLE capability_revision ADD COLUMN legacy_mcp_intent MEDIUMTEXT NULL;
