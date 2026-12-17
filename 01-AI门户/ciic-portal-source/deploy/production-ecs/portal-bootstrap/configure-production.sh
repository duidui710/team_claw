#!/usr/bin/env bash
# Fresh setup only. Creates credentials and a read-only login Job, NOT the portal.
set -Eeuo pipefail
set +x
export LC_ALL=C
umask 077
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
[[ ${EUID} -eq 0 && $(hostnamectl --static) == mateclaw-prod-control ]]
[[ $(kubectl config view --minify -o jsonpath='{.clusters[0].cluster.server}') == https://10.13.7.213:6443 ]]
sha256sum --check --strict SHA256SUMS
command -v openssl >/dev/null
[[ -d /dev/shm && -w /dev/shm ]]
kubectl get node mateclaw-prod-worker1 >/dev/null
if kubectl get namespace mateclaw >/dev/null 2>&1; then
  echo 'STOP: mateclaw namespace already exists. Do not regenerate keys or rerun initial setup blindly.'
  exit 1
fi

read -rp 'Database username [root]: ' DB_USERNAME
DB_USERNAME=${DB_USERNAME:-root}
if [[ $DB_USERNAME == root ]]; then
  echo 'root is for internal initialization/validation only; use a database-scoped account before opening production.'
  read -rp 'Type INTERNAL to acknowledge: ' ROOT_ACK
  [[ $ROOT_ACK == INTERNAL ]] || exit 1
fi
read -rsp 'Production database password (hidden): ' DB_PASSWORD; echo
[[ -n "$DB_PASSWORD" ]] || { echo 'Empty database password; nothing created.'; exit 1; }
read -rsp 'Portal admin initial password (12+ characters, 3 categories; hidden): ' ADMIN_PASSWORD; echo
read -rsp 'Repeat portal admin password (hidden): ' ADMIN_REPEAT; echo
[[ "$ADMIN_PASSWORD" == "$ADMIN_REPEAT" && ${#ADMIN_PASSWORD} -ge 12 ]] || { echo 'Administrator password mismatch or too short; nothing created.'; exit 1; }
[[ "$ADMIN_PASSWORD" =~ ^[[:print:]]+$ ]] || { echo 'Use printable ASCII characters for this bootstrap password; nothing created.'; exit 1; }
CATEGORIES=0
[[ "$ADMIN_PASSWORD" =~ [A-Z] ]] && CATEGORIES=$((CATEGORIES+1))
[[ "$ADMIN_PASSWORD" =~ [a-z] ]] && CATEGORIES=$((CATEGORIES+1))
[[ "$ADMIN_PASSWORD" =~ [0-9] ]] && CATEGORIES=$((CATEGORIES+1))
[[ "$ADMIN_PASSWORD" =~ [^a-zA-Z0-9] ]] && CATEGORIES=$((CATEGORIES+1))
[[ $CATEGORIES -ge 3 ]] || { echo 'Administrator password needs 3 categories; nothing created.'; exit 1; }

TEMP_DIR=$(mktemp -d /dev/shm/mateclaw-bootstrap.XXXXXX)
cleanup() {
  unset DB_PASSWORD ADMIN_PASSWORD ADMIN_REPEAT
  case "$TEMP_DIR" in /dev/shm/mateclaw-bootstrap.*)
    rm -f -- "$TEMP_DIR/DB_USERNAME" "$TEMP_DIR/DB_PASSWORD" "$TEMP_DIR/JWT_SECRET" "$TEMP_DIR/MATECLAW_SETTING_KEY" "$TEMP_DIR/MATECLAW_ADMIN_PASSWORD"
    rmdir -- "$TEMP_DIR" ;;
  esac
}
trap cleanup EXIT
printf %s "$DB_USERNAME" > "$TEMP_DIR/DB_USERNAME"
printf %s "$DB_PASSWORD" > "$TEMP_DIR/DB_PASSWORD"
printf %s "$ADMIN_PASSWORD" > "$TEMP_DIR/MATECLAW_ADMIN_PASSWORD"
openssl rand -hex 48 | tr -d '\n' > "$TEMP_DIR/JWT_SECRET"
openssl rand -hex 32 | tr -d '\n' > "$TEMP_DIR/MATECLAW_SETTING_KEY"
unset DB_PASSWORD ADMIN_PASSWORD ADMIN_REPEAT

kubectl create namespace mateclaw
kubectl label namespace mateclaw app.kubernetes.io/managed-by=mateclaw-production
kubectl -n mateclaw create secret generic mateclaw-secrets \
  --from-file=DB_USERNAME="$TEMP_DIR/DB_USERNAME" \
  --from-file=DB_PASSWORD="$TEMP_DIR/DB_PASSWORD" \
  --from-file=JWT_SECRET="$TEMP_DIR/JWT_SECRET" \
  --from-file=MATECLAW_SETTING_KEY="$TEMP_DIR/MATECLAW_SETTING_KEY" \
  --from-file=MATECLAW_ADMIN_PASSWORD="$TEMP_DIR/MATECLAW_ADMIN_PASSWORD"
kubectl apply -f configmap.yaml
kubectl -n mateclaw create configmap mateclaw-db-preflight-code --from-file=DbPreflight.class
kubectl create -f db-login-job.yaml
echo 'Credentials configured. Portal NOT started. No PV, Service or Deployment created.'
echo 'TLS uses VERIFY_IDENTITY. If the private CA is untrusted, provide the approved CA; do not disable verification.'
for attempt in {1..75}; do
  complete=$(kubectl -n mateclaw get job mateclaw-db-login-preflight -o jsonpath='{.status.succeeded}')
  failed=$(kubectl -n mateclaw get job mateclaw-db-login-preflight -o jsonpath='{.status.failed}')
  if [[ "$complete" == 1 ]]; then
    kubectl -n mateclaw logs job/mateclaw-db-login-preflight
    echo 'PRODUCTION_CREDENTIAL_STAGE_READY. No table initialization has been performed.'
    exit 0
  fi
  if [[ -n "$failed" && "$failed" != 0 ]]; then break; fi
  sleep 2
done
echo 'STOP: login/TLS/schema preflight did not complete successfully. Credentials retained; do NOT rerun or delete Secrets.'
kubectl -n mateclaw get pods -o wide
kubectl -n mateclaw logs job/mateclaw-db-login-preflight || true
exit 1
