#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
bash scripts/local-k8s-keepalive.sh start

docker start mateclaw-local-control-plane mateclaw-local-worker >/dev/null
for _ in $(seq 1 60); do
  if kubectl get --raw=/readyz >/dev/null 2>&1; then
    break
  fi
  sleep 2
done

kubectl wait --for=condition=Ready nodes --all --timeout=3m
kubectl get nodes -o wide
