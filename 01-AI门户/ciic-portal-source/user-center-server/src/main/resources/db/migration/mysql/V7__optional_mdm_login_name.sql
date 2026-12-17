-- MDM creates personnel before IAM assigns a login name.
ALTER TABLE uc_user MODIFY COLUMN login_name varchar(100) NULL;
