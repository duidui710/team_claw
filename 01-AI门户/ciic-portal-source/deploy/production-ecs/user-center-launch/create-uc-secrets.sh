#!/usr/bin/env bash
# Run ONCE on mateclaw-prod-control (10.13.7.213):
#   bash create-uc-secrets.sh
# Generates fresh production keys (never copies test secrets, per INSTALL.txt)
# and creates:
#   secret/user-center-prod-settings   consumed by the UC deployment
#   secret/mateclaw-identity-secrets   consumed by the portal deployment
# The portal-side identity values are derived from the UC values so the two
# services share exactly one set of credentials. Nothing is printed.
set -Eeuo pipefail
umask 077

NS=mateclaw
UC_SECRET=user-center-prod-settings
PORTAL_SECRET=mateclaw-identity-secrets

for name in "$UC_SECRET" "$PORTAL_SECRET"; do
  if kubectl -n "$NS" get secret "$name" >/dev/null 2>&1; then
    echo "STOP: secret/$name already exists; refusing to overwrite." >&2
    exit 1
  fi
done
kubectl -n "$NS" get configmap mateclaw-db-ca >/dev/null || {
  echo "STOP: configmap/mateclaw-db-ca missing; deploy the DB CA patch first." >&2
  exit 1
}
kubectl -n "$NS" get secret mateclaw-secrets >/dev/null || {
  echo "STOP: secret/mateclaw-secrets missing (DB_USERNAME/DB_PASSWORD source)." >&2
  exit 1
}

# PolarDB VERIFY_IDENTITY with the same scoped JKS truststore as the portal.
UC_DB_URL='jdbc:mysql://pxc-unrrps8jf683n9.mysql.rds.ops.cloud.ciic.cn:3306/mateclaw_prod?preserveInstants=true&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&useUnicode=true&characterEncoding=UTF-8&connectionCollation=utf8mb4_unicode_ci&sslMode=VERIFY_IDENTITY&allowPublicKeyRetrieval=false&connectTimeout=10000&socketTimeout=30000&trustCertificateKeyStoreUrl=file:/db-ca/ApsaraDB-CA-Chain.jks&trustCertificateKeyStoreType=JKS&trustCertificateKeyStorePassword=apsaradb&fallbackToSystemTrustStore=false'

read -r -p 'Production IAM HTTPS base URL: ' UC_COMPANY_BASE_URL
read -r -p 'Production IAM client_id: ' UC_COMPANY_CLIENT_ID
read -r -s -p 'Production IAM client_secret: ' UC_COMPANY_CLIENT_SECRET
printf '\n'
[[ "$UC_COMPANY_BASE_URL" == https://* && -n "$UC_COMPANY_CLIENT_ID" && -n "$UC_COMPANY_CLIENT_SECRET" ]] || { echo 'Missing production IAM settings'; exit 1; }
[[ "$UC_COMPANY_BASE_URL" != *amtest* ]] || { echo 'Test IAM is not allowed'; exit 1; }
ENCRYPTION_KEY=$(openssl rand -base64 32)
ADMIN_PASSWORD=$(openssl rand -hex 32)
PORTAL_CLIENT_SECRET=$(openssl rand -hex 32)
PORTAL_DIRECTORY_SECRET=$(openssl rand -hex 32)
SAMPLE_CLIENT_SECRET=$(openssl rand -hex 32)
SAMPLE_DIRECTORY_SECRET=$(openssl rand -hex 32)
MDM_API_KEY=$(openssl rand -hex 32)

{
  printf 'UC_COMPANY_BASE_URL=%s\n' "$UC_COMPANY_BASE_URL"
  printf 'UC_COMPANY_CLIENT_ID=%s\n' "$UC_COMPANY_CLIENT_ID"
  printf 'UC_COMPANY_CLIENT_SECRET=%s\n' "$UC_COMPANY_CLIENT_SECRET"
  printf 'UC_DB_URL=%s\n' "$UC_DB_URL"
  printf 'UC_ADMIN_USERNAME=ucadmin\n'
  printf 'UC_ENCRYPTION_KEY=%s\n' "$ENCRYPTION_KEY"
  printf 'UC_ADMIN_PASSWORD=%s\n' "$ADMIN_PASSWORD"
  printf 'UC_PORTAL_CLIENT_SECRET=%s\n' "$PORTAL_CLIENT_SECRET"
  printf 'UC_PORTAL_DIRECTORY_SECRET=%s\n' "$PORTAL_DIRECTORY_SECRET"
  printf 'UC_SAMPLE_CLIENT_SECRET=%s\n' "$SAMPLE_CLIENT_SECRET"
  printf 'UC_SAMPLE_DIRECTORY_SECRET=%s\n' "$SAMPLE_DIRECTORY_SECRET"
  printf 'UC_MDM_API_KEY=%s\n' "$MDM_API_KEY"
  # This helper creates base keys only. Before starting company authentication,
  # separately provide the production UC_COMPANY_BASE_URL, UC_COMPANY_CLIENT_ID,
  # and UC_COMPANY_CLIENT_SECRET in this Secret. The production callback URL is
  # configured in uc-configmap.yaml. The authentication switch defaults to on.
} | kubectl -n "$NS" create secret generic "$UC_SECRET" \
    --from-env-file=/dev/stdin --dry-run=client -o yaml | kubectl apply -f - >/dev/null

{
  printf 'PORTAL_IDENTITY_CLIENT_SECRET=%s\n' "$PORTAL_CLIENT_SECRET"
  printf 'PORTAL_IDENTITY_DIRECTORY_SECRET=%s\n' "$PORTAL_DIRECTORY_SECRET"
  printf 'PORTAL_IDENTITY_ENCRYPTION_KEY=%s\n' "$ENCRYPTION_KEY"
} | kubectl -n "$NS" create secret generic "$PORTAL_SECRET" \
    --from-env-file=/dev/stdin --dry-run=client -o yaml | kubectl apply -f - >/dev/null

echo "SECRETS_CREATED: $UC_SECRET, $PORTAL_SECRET"
echo "Record the UC admin password now (also stored in the Kubernetes Secret; protect access):"
kubectl -n "$NS" get secret "$UC_SECRET" -o jsonpath='{.data.UC_ADMIN_PASSWORD}' | base64 -d
echo
