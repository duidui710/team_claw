#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

# Keep the cluster definition and locally built images, but stop its two Kind
# nodes so an idle smoke-test environment does not keep consuming CPU/RAM.
for node in mateclaw-local-control-plane mateclaw-local-worker; do
  if docker container inspect "$node" >/dev/null 2>&1; then
    docker stop "$node" >/dev/null
  fi
done

bash scripts/local-k8s-keepalive.sh stop
printf 'MateClaw local Kubernetes environment paused.\n'
printf 'Resume with: bash scripts/local-k8s-resume.sh\n'
