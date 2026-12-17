#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
case "$(uname -m)" in
  arm64|aarch64) ;;
  *) echo 'This package is for Apple Silicon / ARM64 only.'; exit 1 ;;
esac
command -v docker >/dev/null || { echo 'Install and open Docker Desktop for Apple Silicon first.'; exit 1; }
docker info >/dev/null
docker compose version >/dev/null
[ -f .env ] || { echo 'Run bash configure.sh, then fill the company search credentials in .env.'; exit 1; }
shasum -a 256 -c SHA256SUMS
docker compose config --quiet
docker compose up -d --build --wait --wait-timeout 900
echo 'Portal: http://localhost:18080/portal/'
echo 'Login: admin (password in .env). Configure model providers through the portal.'
