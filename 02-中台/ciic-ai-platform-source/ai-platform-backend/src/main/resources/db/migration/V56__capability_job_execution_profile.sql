-- Execution family is set at admission, not inferred from the current phase.
ALTER TABLE capability_job ADD COLUMN execution_profile VARCHAR(32) NOT NULL DEFAULT 'ORDINARY';

UPDATE capability_job j SET execution_profile='LEGACY_MCP_RELEASE'
WHERE j.kind='RELEASE' AND (LEFT(j.phase,7)='LEGACY_' OR EXISTS (
    SELECT 1 FROM capability_native_step s WHERE s.job_id=j.id AND s.step_key LIKE 'legacy-mcp-%'
));
