-- Move legacy assistant-wide TEAM memory into the assistant's original
-- workspace. Configuration/persona files remain in the empty owner bucket.
-- Prefer an already-created workspace-scoped row over its legacy duplicate.
DELETE FROM mate_workspace_file legacy
USING mate_agent a, mate_workspace_file scoped
WHERE a.id = legacy.agent_id
  AND scoped.agent_id = legacy.agent_id
  AND scoped.filename = legacy.filename
  AND scoped.owner_key = 'workspace:' || a.workspace_id::VARCHAR
  AND legacy.scope = 'TEAM'
  AND (legacy.owner_key IS NULL OR legacy.owner_key = '')
  AND a.workspace_id IS NOT NULL
  AND (
      legacy.filename = 'MEMORY.md'
      OR legacy.filename LIKE 'memory/%'
      OR legacy.filename LIKE 'structured/%'
  );

UPDATE mate_workspace_file f
SET owner_key = 'workspace:' || a.workspace_id::VARCHAR
FROM mate_agent a
WHERE a.id = f.agent_id
  AND f.scope = 'TEAM'
  AND (f.owner_key IS NULL OR f.owner_key = '')
  AND a.workspace_id IS NOT NULL
  AND (
      f.filename = 'MEMORY.md'
      OR f.filename LIKE 'memory/%'
      OR f.filename LIKE 'structured/%'
  );

UPDATE mate_memory_recall r
SET owner_key = 'workspace:' || a.workspace_id::VARCHAR
FROM mate_agent a
WHERE a.id = r.agent_id
  AND r.scope = 'TEAM'
  AND (r.owner_key IS NULL OR r.owner_key = '')
  AND a.workspace_id IS NOT NULL;

UPDATE mate_fact f
SET owner_key = 'workspace:' || a.workspace_id::VARCHAR
FROM mate_agent a
WHERE a.id = f.agent_id
  AND f.scope = 'TEAM'
  AND (f.owner_key IS NULL OR f.owner_key = '')
  AND a.workspace_id IS NOT NULL;
