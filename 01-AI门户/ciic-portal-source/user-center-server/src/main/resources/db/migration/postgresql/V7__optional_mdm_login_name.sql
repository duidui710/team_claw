-- MDM creates personnel before IAM assigns a login name.
ALTER TABLE uc_user ALTER COLUMN login_name DROP NOT NULL;
