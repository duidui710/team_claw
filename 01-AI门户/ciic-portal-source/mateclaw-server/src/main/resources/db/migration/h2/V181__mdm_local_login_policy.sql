ALTER TABLE mate_user ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE mate_user ADD COLUMN IF NOT EXISTS mdm_person_code VARCHAR(128);

UPDATE mate_user u
SET mdm_person_code = (
    SELECT MIN(p.code) FROM mate_mdm_person p WHERE p.username = u.username
)
WHERE u.mdm_person_code IS NULL
  AND (SELECT COUNT(*) FROM mate_mdm_person p WHERE p.username = u.username) = 1;

UPDATE mate_user SET must_change_password = TRUE WHERE mdm_person_code IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uk_mate_user_mdm_person_code ON mate_user (mdm_person_code);
