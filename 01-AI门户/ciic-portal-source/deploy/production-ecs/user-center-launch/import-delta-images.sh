#!/usr/bin/env bash
# Production worker1/containerd 2.2.x only. Does not update Kubernetes objects.
set -Eeuo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
case "${1:-}" in ''|--check-only) ;; *) echo 'Usage: bash import-delta-images.sh [--check-only]' >&2; exit 2 ;; esac
sha256sum -c DELTA_SHA256SUMS
task_tmp=$(mktemp -d)
trap 'rm -rf -- "$task_tmp"' EXIT
ctr -n k8s.io content ls -q | LC_ALL=C sort -u > "$task_tmp/available"
LC_ALL=C sort -u required-base-content.txt > "$task_tmp/required"
LC_ALL=C comm -23 "$task_tmp/required" "$task_tmp/available" > "$task_tmp/missing"
if [[ -s "$task_tmp/missing" ]]; then
  echo 'STOP: required old image content is missing. Nothing imported.' >&2
  cat "$task_tmp/missing" >&2
  echo 'Reimport the original 20261204 image archive already on this node, or use the full 20261210 archive. Do not delete old images/content.' >&2
  exit 1
fi
echo 'PASS: required old image content is present.'
[[ "${1:-}" != --check-only ]] || exit 0
gzip -dc ciic-prod-20261210-delta-images.tar.gz | ctr -n k8s.io images import --local --platform linux/amd64 --label io.cri-containerd.image=managed -
ctr -n k8s.io images ls > "$task_tmp/images"
while IFS=$'\t' read -r task_image task_digest; do
  actual=$(awk -v image="$task_image" '$1 == image { print $3 }' "$task_tmp/images")
  [[ "$actual" == "$task_digest" ]] || { echo "STOP: unexpected image target for $task_image" >&2; exit 1; }
done < expected-delta-images.tsv
echo 'PASS: both new image targets match the full release. Kubernetes deployments have not been changed.'
