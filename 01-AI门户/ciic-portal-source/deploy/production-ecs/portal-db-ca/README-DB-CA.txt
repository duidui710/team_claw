Production database CA patch, 2026-10-26

Extract this ZIP locally and upload its CONTENTS to /data on 10.13.7.213.
Run: bash /data/apply-db-ca.sh

Preserves all existing Secrets, database credentials, JWT/settings keys and admin password.
Replaces ONLY the failed mateclaw-db-login-preflight Job after saving its logs.
Creates a public CA ConfigMap and a CA-aware preflight code ConfigMap.
Adds MySQL Connector/J scoped truststore parameters, preserving VERIFY_IDENTITY.
Does not change the JVM-wide HTTPS truststore.
Does not start Spring/Flyway, create database tables or deploy the portal.
The validation uses SELECT statements only and expects an empty mateclaw_prod database.

The vendor truststore password apsaradb protects a CA-only truststore; it is NOT a database credential.
Future portal Deployment must mount ConfigMap mateclaw-db-ca at /db-ca read-only.
Do not rerun configure-production.sh or remove production Secrets.
If verification fails, retain resources and inspect the error; do not disable TLS/hostname verification.

Official Connector/J scoped truststore documentation:
https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-security.html
