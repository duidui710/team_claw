ALTER TABLE capability_job
    ADD COLUMN model_scope_migration BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN compatible_trial_revisions JSON,
    ADD INDEX capability_job_migration (capability_id, revision_id, model_scope_migration, state);
