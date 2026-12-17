-- Move legacy assistant-wide TEAM memory into the assistant's original
-- workspace. Configuration/persona files remain in the empty owner bucket.
-- Prefer an already-created workspace-scoped row over its legacy duplicate.
DELETE legacy
FROM mate_workspace_file legacy
JOIN mate_agent a ON a.id = legacy.agent_id
JOIN mate_workspace_file scoped
  ON scoped.agent_id = legacy.agent_id
 AND scoped.filename = legacy.filename
 AND scoped.owner_key = CONCAT('workspace:', a.workspace_id)
WHERE legacy.scope = 'TEAM'
  AND (legacy.owner_key IS NULL OR legacy.owner_key = '')
  AND a.workspace_id IS NOT NULL
  AND (
      legacy.filename = 'MEMORY.md'
      OR legacy.filename LIKE 'memory/%'
      OR legacy.filename LIKE 'structured/%'
  );

UPDATE mate_workspace_file f
JOIN mate_agent a ON a.id = f.agent_id
SET f.owner_key = CONCAT('workspace:', a.workspace_id)
WHERE f.scope = 'TEAM'
  AND (f.owner_key IS NULL OR f.owner_key = '')
  AND a.workspace_id IS NOT NULL
  AND (
      f.filename = 'MEMORY.md'
      OR f.filename LIKE 'memory/%'
      OR f.filename LIKE 'structured/%'
  );

UPDATE mate_memory_recall r
JOIN mate_agent a ON a.id = r.agent_id
SET r.owner_key = CONCAT('workspace:', a.workspace_id)
WHERE r.scope = 'TEAM'
  AND (r.owner_key IS NULL OR r.owner_key = '')
  AND a.workspace_id IS NOT NULL;

UPDATE mate_fact f
JOIN mate_agent a ON a.id = f.agent_id
SET f.owner_key = CONCAT('workspace:', a.workspace_id)
WHERE f.scope = 'TEAM'
  AND (f.owner_key IS NULL OR f.owner_key = '')
  AND a.workspace_id IS NOT NULL;
