-- Move legacy TEAM memory rows from the assistant-wide empty owner bucket to
-- the workspace that owned the assistant before the single-assistant model.
-- Assistant configuration files (AGENTS.md / SOUL.md / etc.) intentionally
-- remain unscoped.
-- If the application has already created the workspace-scoped file, keep that
-- newer scoped row and remove the legacy shared duplicate before changing the
-- owner key. Otherwise the unique (agent_id, filename, owner_key) index would
-- reject the UPDATE and prevent the server from starting.
DELETE FROM mate_workspace_file
WHERE id IN (
    SELECT legacy.id
    FROM mate_workspace_file legacy
    JOIN mate_agent a ON a.id = legacy.agent_id
    JOIN mate_workspace_file scoped
      ON scoped.agent_id = legacy.agent_id
     AND scoped.filename = legacy.filename
     AND scoped.owner_key = 'workspace:' || CAST(a.workspace_id AS VARCHAR)
    WHERE legacy.scope = 'TEAM'
      AND (legacy.owner_key IS NULL OR legacy.owner_key = '')
      AND a.workspace_id IS NOT NULL
      AND (
          legacy.filename = 'MEMORY.md'
          OR legacy.filename LIKE 'memory/%'
          OR legacy.filename LIKE 'structured/%'
      )
);

UPDATE mate_workspace_file f
SET owner_key = 'workspace:' || (
    SELECT CAST(a.workspace_id AS VARCHAR)
    FROM mate_agent a
    WHERE a.id = f.agent_id
)
WHERE f.scope = 'TEAM'
  AND (f.owner_key IS NULL OR f.owner_key = '')
  AND (
      f.filename = 'MEMORY.md'
      OR f.filename LIKE 'memory/%'
      OR f.filename LIKE 'structured/%'
  )
  AND EXISTS (
      SELECT 1 FROM mate_agent a
      WHERE a.id = f.agent_id AND a.workspace_id IS NOT NULL
  );

UPDATE mate_memory_recall r
SET owner_key = 'workspace:' || (
    SELECT CAST(a.workspace_id AS VARCHAR)
    FROM mate_agent a
    WHERE a.id = r.agent_id
)
WHERE r.scope = 'TEAM'
  AND (r.owner_key IS NULL OR r.owner_key = '')
  AND EXISTS (
      SELECT 1 FROM mate_agent a
      WHERE a.id = r.agent_id AND a.workspace_id IS NOT NULL
  );

UPDATE mate_fact f
SET owner_key = 'workspace:' || (
    SELECT CAST(a.workspace_id AS VARCHAR)
    FROM mate_agent a
    WHERE a.id = f.agent_id
)
WHERE f.scope = 'TEAM'
  AND (f.owner_key IS NULL OR f.owner_key = '')
  AND EXISTS (
      SELECT 1 FROM mate_agent a
      WHERE a.id = f.agent_id AND a.workspace_id IS NOT NULL
  );
