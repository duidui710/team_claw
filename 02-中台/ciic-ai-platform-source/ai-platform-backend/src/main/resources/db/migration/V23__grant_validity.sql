ALTER TABLE capability_grant
 ADD COLUMN valid_from DATETIME(3) NULL,
 ADD COLUMN expires_at DATETIME(3) NULL;
