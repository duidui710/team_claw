#!/usr/bin/env sh
set -eu

if [ "${1:-}" != "--confirm" ] || [ -z "${2:-}" ]; then
  echo "Usage: $0 --confirm <backup.dump>"
  echo "This replaces objects in the configured MateClaw database."
  exit 2
fi

backup_file=$2
if [ ! -s "$backup_file" ]; then
  echo "Backup file not found or empty: $backup_file" >&2
  exit 2
fi

server_stopped=false
restart_server() {
  if [ "$server_stopped" = "true" ]; then
    docker compose start mateclaw-server >/dev/null
  fi
}
trap restart_server EXIT

docker compose stop mateclaw-server
server_stopped=true
docker compose exec -T postgres sh -c \
  'PGPASSWORD="$POSTGRES_PASSWORD" pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists --no-owner --exit-on-error' \
  < "$backup_file"
docker compose start mateclaw-server
server_stopped=false
trap - EXIT

echo "Restore completed from: $backup_file"
