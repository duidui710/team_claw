#!/usr/bin/env sh
set -eu

output_file="${1:-backups/mateclaw-$(date +%Y%m%d-%H%M%S).dump}"
output_dir=$(dirname "$output_file")
mkdir -p "$output_dir"

docker compose exec -T postgres sh -c \
  'PGPASSWORD="$POSTGRES_PASSWORD" pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom --no-owner' \
  > "$output_file"

test -s "$output_file"
echo "Backup created: $output_file"
