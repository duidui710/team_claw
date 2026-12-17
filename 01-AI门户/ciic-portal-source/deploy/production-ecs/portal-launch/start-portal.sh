#!/usr/bin/env bash
set +x
set -euo pipefail
umask 077
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
sha256sum -c PORTAL-LAUNCH-SHA256SUMS
[[ "$(hostname -s)" == mateclaw-prod-control ]] || { echo 'STOP: run on 213 control only'; exit 1; }
[[ "$(kubectl config view --minify -o jsonpath='{.clusters[0].cluster.server}')" == https://10.13.7.213:6443 ]] || { echo 'STOP: unexpected cluster'; exit 1; }
[[ "$(kubectl -n mateclaw get job mateclaw-db-login-preflight -o jsonpath='{.status.succeeded}')" == 1 ]] || { echo 'STOP: database preflight has not passed'; exit 1; }
[[ -z "$(kubectl -n mateclaw get deployment mateclaw-server --ignore-not-found -o name)" ]] || { echo 'STOP: portal Deployment already exists; inspect its status and logs instead of rerunning'; exit 1; }
[[ "$(kubectl get node mateclaw-prod-worker1 -o jsonpath='{.status.conditions[?(@.type=="Ready")].status}')" == True ]] || { echo 'STOP: worker1 not Ready'; exit 1; }
for object in 'configmap/mateclaw-db-ca' 'secret/mateclaw-secrets'; do kubectl -n mateclaw get "$object" >/dev/null; done
expected='jdbc:mysql://pxc-unrrps8jf683n9.mysql.rds.ops.cloud.ciic.cn:3306/mateclaw_prod?sslMode=VERIFY_IDENTITY&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=false&connectTimeout=10000&socketTimeout=15000&trustCertificateKeyStoreUrl=file:/db-ca/ApsaraDB-CA-Chain.jks&trustCertificateKeyStoreType=JKS&trustCertificateKeyStorePassword=apsaradb&fallbackToSystemTrustStore=false'
[[ "$(kubectl -n mateclaw get configmap mateclaw-config -o jsonpath='{.data.DB_JDBC_URL}')" == "$expected" ]] || { echo 'STOP: database or TLS configuration changed'; exit 1; }
for field in MATECLAW_PERSONAL_WORKSPACE_ENABLED DB_FLYWAY_ENABLED CIIC_SEARCH_FORCE_ONLY; do
  [[ "$(kubectl -n mateclaw get configmap mateclaw-config -o "jsonpath={.data.$field}")" == true ]] || { echo "STOP: expected $field=true"; exit 1; }
done
[[ "$(kubectl -n mateclaw get configmap mateclaw-config -o jsonpath='{.data.MATECLAW_FLYWAY_AUTO_REPAIR}')" == false ]] || { echo 'STOP: automatic migration repair must be disabled'; exit 1; }
for object in 'pv/mateclaw-prod-data' 'pvc/mateclaw-prod-data' 'service/mateclaw-server'; do
  owner=$(kubectl -n mateclaw get "$object" --ignore-not-found -o jsonpath='{.metadata.labels.portal-release}')
  present=$(kubectl -n mateclaw get "$object" --ignore-not-found -o name)
  [[ -z "$present" || "$owner" == production-20261026 ]] || { echo "STOP: unrelated existing resource $object"; exit 1; }
done
temp_dir=''
cleanup() { unset entered; if [[ -n "$temp_dir" ]]; then rm -f -- "$temp_dir/CIIC_SEARCH_APP_ID" "$temp_dir/CIIC_SEARCH_API_KEY" "$temp_dir/CIIC_SEARCH_API_SECRET"; rmdir -- "$temp_dir"; fi; }
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
if [[ -z "$(kubectl -n mateclaw get secret mateclaw-search-secrets --ignore-not-found -o name)" ]]; then
  temp_dir=$(mktemp -d /dev/shm/mateclaw-search.XXXXXXXX)
  echo 'Enter approved company-search credentials. Input is hidden. No credentials are sent to chat.'
  for field in CIIC_SEARCH_APP_ID CIIC_SEARCH_API_KEY CIIC_SEARCH_API_SECRET; do
    IFS= read -r -s -p "$field (hidden): " entered </dev/tty
    printf '\n'
    [[ -n "$entered" && "$entered" != *[[:space:]]* ]] || { echo 'STOP: empty value or whitespace; no Secret created'; exit 1; }
    printf '%s' "$entered" >"$temp_dir/$field"
    unset entered
  done
  kubectl -n mateclaw create secret generic mateclaw-search-secrets \
    --from-file=CIIC_SEARCH_APP_ID="$temp_dir/CIIC_SEARCH_APP_ID" \
    --from-file=CIIC_SEARCH_API_KEY="$temp_dir/CIIC_SEARCH_API_KEY" \
    --from-file=CIIC_SEARCH_API_SECRET="$temp_dir/CIIC_SEARCH_API_SECRET"
  cleanup
  temp_dir=''
else
  echo 'Existing company-search Secret retained.'
fi
kubectl apply --dry-run=server -f portal-storage.yaml -f portal-deployment.yaml -f portal-service.yaml >/dev/null
echo 'Starting portal: first start runs Flyway table initialization in mateclaw_prod. No database repair or gateway changes.'
kubectl apply -f portal-storage.yaml
kubectl -n mateclaw wait --for=jsonpath='{.status.phase}'=Bound pvc/mateclaw-prod-data --timeout=60s
kubectl apply -f portal-deployment.yaml
for attempt in {1..150}; do
  ready=$(kubectl -n mateclaw get deployment mateclaw-server -o jsonpath='{.status.availableReplicas}')
  if [[ "$ready" == 1 ]]; then
    kubectl apply -f portal-service.yaml
    kubectl -n mateclaw get pods -l app.kubernetes.io/name=mateclaw-server -o wide
    echo 'PORTAL_POD_READY. Service NodePort=30080. Public gateway has NOT been changed.'
    echo 'Next: curl -i --max-time 15 http://10.13.7.214:30080/portal/actuator/health'
    exit 0
  fi
  restarts=$(kubectl -n mateclaw get pods -l app.kubernetes.io/name=mateclaw-server -o jsonpath='{.items[*].status.containerStatuses[*].restartCount}')
  case "$restarts" in ''|0) ;; *) break ;; esac
  sleep 4
done
echo 'STOP: portal did not become available. Database and resources retained. Do not rerun initialization or delete migration history.'
kubectl -n mateclaw get pods -l app.kubernetes.io/name=mateclaw-server -o wide
kubectl -n mateclaw logs deployment/mateclaw-server --tail=100 || true
echo 'Previous-container logs, if needed: kubectl -n mateclaw logs deployment/mateclaw-server --previous --tail=100'
exit 1
