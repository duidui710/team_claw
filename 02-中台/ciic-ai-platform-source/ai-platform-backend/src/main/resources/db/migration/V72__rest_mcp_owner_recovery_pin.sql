-- Admit exact process configuration for an already committed deployment. Old
-- admission rows must not be backfilled from an unverified local configuration.
ALTER TABLE capability_rest_mcp_deployment_admission
    ADD COLUMN owner_config_digest CHAR(64) NULL;
