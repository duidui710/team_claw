#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
if [ -e .env ]; then
  echo '.env already exists; keeping all current secrets unchanged.'
  exit 0
fi
command -v openssl >/dev/null || { echo 'openssl is required.'; exit 1; }
umask 077
random_hex() { openssl rand -hex 24; }
# Generated locally on the recipient's machine; never shared with the sender.
printf '%s\n' \
  "DB_PASSWORD=$(random_hex)" \
  "DB_ROOT_PASSWORD=$(random_hex)" \
  "JWT_SECRET=$(random_hex)" \
  "MATECLAW_SETTING_KEY=$(random_hex)" \
  "MATECLAW_ADMIN_PASSWORD=Ai9!$(random_hex)" \
  'MATECLAW_MDM_ENABLED=false' \
  "MATECLAW_MDM_API_KEY=$(openssl rand -hex 32)" \
  'MATECLAW_MDM_REQUIRE_VERSION=true' \
  'CIIC_SEARCH_APP_ID=' \
  'CIIC_SEARCH_API_KEY=' \
  'CIIC_SEARCH_API_SECRET=' > .env
echo 'Created private .env. Fill the three CIIC_SEARCH fields using authorized credentials.'
echo 'Admin username: admin. Read MATECLAW_ADMIN_PASSWORD in .env for the password.'
echo 'Do not send .env, logs or database volumes back to the sender.'
