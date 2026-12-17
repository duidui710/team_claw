#!/usr/bin/env bash
set -euo pipefail
umask 077
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
sha256sum -c DB-CA-SHA256SUMS
[[ "$(hostname -s)" == mateclaw-prod-control ]] || { echo 'STOP: run on production control only'; exit 1; }
[[ "$(kubectl config view --minify -o jsonpath='{.clusters[0].cluster.server}')" == https://10.13.7.213:6443 ]] || { echo 'STOP: unexpected cluster'; exit 1; }
kubectl get namespace mateclaw >/dev/null
kubectl -n mateclaw get secret mateclaw-secrets >/dev/null
if [[ -n "$(kubectl -n mateclaw get deployment -o name)" ]]; then
  echo 'STOP: application Deployment already exists; review its CA mount first'; exit 1
fi
base='jdbc:mysql://pxc-unrrps8jf683n9.mysql.rds.ops.cloud.ciic.cn:3306/mateclaw_prod?sslMode=VERIFY_IDENTITY&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=false&connectTimeout=10000&socketTimeout=15000'
url="${base}&trustCertificateKeyStoreUrl=file:/db-ca/ApsaraDB-CA-Chain.jks&trustCertificateKeyStoreType=JKS&trustCertificateKeyStorePassword=apsaradb&fallbackToSystemTrustStore=false"
current=$(kubectl -n mateclaw get configmap mateclaw-config -o jsonpath='{.data.DB_JDBC_URL}')
[[ "$current" == "$base" || "$current" == "$url" ]] || { echo 'STOP: unexpected database configuration'; exit 1; }
job=mateclaw-db-login-preflight
state=$(kubectl -n mateclaw get job "$job" --ignore-not-found -o jsonpath='{.status.active},{.status.succeeded}')
case "$state" in ''|','|'0,'|',0'|'0,0') ;; *) echo 'STOP: preflight is active or has already succeeded'; exit 1 ;; esac
stamp=$(date +%Y%m%d%H%M%S)
kubectl -n mateclaw logs "job/$job" >"/data/db-preflight-before-ca-${stamp}.log" 2>&1 || true
kubectl -n mateclaw create configmap mateclaw-db-ca --from-file=ApsaraDB-CA-Chain.jks --dry-run=client -o yaml | kubectl apply -f -
kubectl -n mateclaw create configmap mateclaw-db-preflight-ca-code --from-file=DbPreflightCa.class --dry-run=client -o yaml | kubectl apply -f -
kubectl -n mateclaw patch configmap mateclaw-config --type merge -p "{\"data\":{\"DB_JDBC_URL\":\"$url\"}}"
kubectl -n mateclaw delete job "$job" --ignore-not-found --wait=true --timeout=60s
kubectl apply -f db-login-ca-job.yaml
echo 'CA configured for JDBC only. Existing Secrets retained. Portal has NOT started.'
if kubectl -n mateclaw wait --for=condition=complete "job/$job" --timeout=150s; then
  kubectl -n mateclaw logs "job/$job"
  echo 'DB_CA_PREFLIGHT_OK. Future portal Deployment must mount mateclaw-db-ca at /db-ca read-only.'
else
  kubectl -n mateclaw get pods -l "job-name=$job" -o wide
  kubectl -n mateclaw logs "job/$job" || true
  echo 'STOP: CA/login/schema verification failed. Resources retained for diagnosis.'
  exit 1
fi
