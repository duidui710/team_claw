#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
bash configure.sh
shasum -a 256 -c SHA256SUMS
docker compose -f compose.local.yaml up -d --build --wait --wait-timeout 900
echo 'Portal: http://localhost:18080/portal/'
echo 'Local demo: web search disabled. Configure a model through the portal.'
