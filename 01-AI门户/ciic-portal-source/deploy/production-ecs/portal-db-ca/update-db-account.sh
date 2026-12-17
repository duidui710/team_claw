#!/usr/bin/env bash
# Update only two database Secret keys; retain all portal signing/encryption keys.
set +x
set -euo pipefail
umask 077
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
[[ "$(hostname -s)" == mateclaw-prod-control ]] || { echo 'STOP: run on production control only'; exit 1; }
[[ "$(kubectl config view --minify -o jsonpath='{.clusters[0].cluster.server}')" == https://10.13.7.213:6443 ]] || { echo 'STOP: unexpected cluster'; exit 1; }
sha256sum -c DB-CA-SHA256SUMS
kubectl -n mateclaw get secret mateclaw-secrets >/dev/null
[[ -z "$(kubectl -n mateclaw get deployment -o name)" ]] || { echo 'STOP: portal Deployment exists; review before changing credentials'; exit 1; }
state=$(kubectl -n mateclaw get job mateclaw-db-login-preflight --ignore-not-found -o jsonpath='{.status.active},{.status.succeeded}')
case "$state" in ''|','|'0,'|',0'|'0,0') ;; *) echo 'STOP: preflight is active or already succeeded'; exit 1 ;; esac
expected='jdbc:mysql://pxc-unrrps8jf683n9.mysql.rds.ops.cloud.ciic.cn:3306/mateclaw_prod?sslMode=VERIFY_IDENTITY&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=false&connectTimeout=10000&socketTimeout=15000&trustCertificateKeyStoreUrl=file:/db-ca/ApsaraDB-CA-Chain.jks&trustCertificateKeyStoreType=JKS&trustCertificateKeyStorePassword=apsaradb&fallbackToSystemTrustStore=false'
[[ "$(kubectl -n mateclaw get configmap mateclaw-config -o jsonpath='{.data.DB_JDBC_URL}')" == "$expected" ]] || { echo 'STOP: unexpected database or TLS configuration'; exit 1; }
patch_file=''
cleanup() {
  unset db_password db_confirmation encoded_password
  if [[ -n "$patch_file" ]]; then rm -f -- "$patch_file"; fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
printf '%s\n' 'Database username: zhujunjie' 'Enter the PRODUCTION DATABASE password, not the portal or DMS login password.'
IFS= read -r -s -p 'Database password (hidden): ' db_password </dev/tty
printf '\n'
[[ -n "$db_password" ]] || { echo 'STOP: empty password'; exit 1; }
IFS= read -r -s -p 'Confirm database password (hidden): ' db_confirmation </dev/tty
printf '\n'
[[ "$db_password" == "$db_confirmation" ]] || { echo 'STOP: passwords differ; nothing changed'; exit 1; }
patch_file=$(mktemp /dev/shm/mateclaw-db-account.XXXXXXXX.json)
encoded_password=$(printf '%s' "$db_password" | base64 -w 0)
printf '{"data":{"DB_USERNAME":"emh1anVuamll","DB_PASSWORD":"%s"}}\n' "$encoded_password" >"$patch_file"
kubectl -n mateclaw patch secret mateclaw-secrets --type merge --patch-file "$patch_file" -o name
cleanup
patch_file=''
echo 'Database account updated to zhujunjie. All other Secret keys retained. Retrying read-only verification.'
bash ./apply-db-ca.sh
