\getenv uc_password UC_DB_PASSWORD
\getenv sample_password SAMPLE_DB_PASSWORD

SELECT format('CREATE ROLE user_center LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD %L', :'uc_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'user_center') \gexec
SELECT format('CREATE ROLE identity_sample LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD %L', :'sample_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'identity_sample') \gexec
SELECT 'CREATE DATABASE user_center OWNER user_center'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'user_center') \gexec
SELECT 'CREATE DATABASE identity_sample OWNER identity_sample'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'identity_sample') \gexec

REVOKE CONNECT ON DATABASE user_center FROM PUBLIC;
REVOKE CONNECT ON DATABASE identity_sample FROM PUBLIC;
GRANT CONNECT ON DATABASE user_center TO user_center;
GRANT CONNECT ON DATABASE identity_sample TO identity_sample;
