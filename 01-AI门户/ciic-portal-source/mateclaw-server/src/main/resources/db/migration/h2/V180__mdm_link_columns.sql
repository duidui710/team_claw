-- V180: Add org_code to mate_user and mate_workspace for MDM-driven linkage.
-- org_code stores the MDM organization CODE so synced users/workspaces can be
-- correlated back to their source master-data record.

ALTER TABLE mate_user ADD COLUMN IF NOT EXISTS org_code VARCHAR(100);
CREATE INDEX IF NOT EXISTS idx_user_org_code ON mate_user(org_code);

ALTER TABLE mate_workspace ADD COLUMN IF NOT EXISTS org_code VARCHAR(100);
CREATE INDEX IF NOT EXISTS idx_workspace_org_code ON mate_workspace(org_code);
