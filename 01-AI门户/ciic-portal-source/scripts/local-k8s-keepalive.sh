#!/usr/bin/env bash
set -euo pipefail

pid_file="/tmp/mateclaw-wsl-keepalive.pid"

case "${1:-start}" in
  start)
    if [[ -f "$pid_file" ]] && kill -0 "$(cat "$pid_file")" 2>/dev/null; then
      exit 0
    fi
    nohup sleep infinity >/tmp/mateclaw-wsl-keepalive.log 2>&1 &
    echo "$!" >"$pid_file"
    ;;
  stop)
    if [[ -f "$pid_file" ]]; then
      kill "$(cat "$pid_file")" 2>/dev/null || true
      rm -f "$pid_file"
    fi
    ;;
  status)
    [[ -f "$pid_file" ]] && kill -0 "$(cat "$pid_file")" 2>/dev/null
    ;;
  *)
    echo "Usage: $0 [start|stop|status]" >&2
    exit 2
    ;;
esac
