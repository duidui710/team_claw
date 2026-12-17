#!/usr/bin/env bash
# Prepare only the application file directory on the designated data node.
# No formatting, database access, Kubernetes writes or recursive permission edits.
set -Eeuo pipefail
[[ ${EUID} -eq 0 ]] || { echo 'Run as root.'; exit 1; }
[[ $(hostnamectl --static) == mateclaw-prod-worker1 ]] || { echo 'STOP: run only on 214 worker1.'; exit 1; }
ip -4 -o addr show dev eth0 | grep -Fq '10.13.7.214/'
mountpoint -q /data
[[ $(findmnt -n -o SOURCE --target /data) == /dev/vdb ]] || { echo 'STOP: unexpected /data device.'; exit 1; }
TARGET=/data/mateclaw-prod
[[ ! -L "$TARGET" ]] || { echo 'STOP: symbolic link at application data path.'; exit 1; }
if [[ -e "$TARGET" ]]; then
  [[ -d "$TARGET" ]] || { echo 'STOP: application data path is not a directory.'; exit 1; }
  [[ -z $(find "$TARGET" -mindepth 1 -maxdepth 1 -print -quit) ]] || { echo 'STOP: directory contains existing files; no changes made.'; exit 1; }
fi
AVAILABLE=$(df -Pk /data | awk 'NR==2 {print $4}')
[[ "$AVAILABLE" =~ ^[0-9]+$ && "$AVAILABLE" -ge 57671680 ]] || { echo 'STOP: less than 55 GiB available; review storage allocation first.'; exit 1; }
install -d -o 10001 -g 10001 -m 0750 "$TARGET"
stat -c '%n owner=%u group=%g mode=%a' "$TARGET"
df -hT /data
echo 'APP_STORAGE_READY 10.13.7.214 /data/mateclaw-prod'
echo 'No database, production Secret, PV or Deployment has been created.'
