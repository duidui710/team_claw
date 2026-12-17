ALTER TABLE mate_user ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE mate_user ADD COLUMN IF NOT EXISTS mdm_person_code VARCHAR(128);

UPDATE mate_user u
SET mdm_person_code = p.code
FROM (
    SELECT username, MIN(code) AS code
    FROM mate_mdm_person
    GROUP BY username
    HAVING COUNT(*) = 1
) p
WHERE u.mdm_person_code IS NULL AND p.username = u.username;

UPDATE mate_user SET must_change_password = TRUE WHERE mdm_person_code IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uk_mate_user_mdm_person_code ON mate_user (mdm_person_code);
