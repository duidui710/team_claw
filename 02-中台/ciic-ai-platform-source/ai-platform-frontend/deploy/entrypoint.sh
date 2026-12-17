#!/bin/sh
set -eu
mkdir -p /tmp/nginx-conf
exec /docker-entrypoint.sh "$@"
