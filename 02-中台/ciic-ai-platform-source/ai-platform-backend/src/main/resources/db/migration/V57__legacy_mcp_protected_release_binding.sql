-- A protected SSE release must keep the expected owner across retries and process restarts.
-- Older diagnostic jobs are not upgraded: they have no independently observed owner.
ALTER TABLE capability_job ADD COLUMN legacy_mcp_protected_binding MEDIUMTEXT NULL;
