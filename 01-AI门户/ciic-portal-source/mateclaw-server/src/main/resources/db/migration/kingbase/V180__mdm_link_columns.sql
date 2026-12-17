-- V180: Add org_code to mate_user and mate_workspace for MDM-driven linkage.

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'mate_user' AND column_name = 'org_code'
    ) THEN
        ALTER TABLE mate_user ADD COLUMN org_code VARCHAR(100);
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_user_org_code ON mate_user(org_code);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'mate_workspace' AND column_name = 'org_code'
    ) THEN
        ALTER TABLE mate_workspace ADD COLUMN org_code VARCHAR(100);
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_workspace_org_code ON mate_workspace(org_code);
