#!/usr/bin/env bash
set -Eeuo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
case "${1:-}" in ''|--check-only) ;; *) echo 'Usage: bash import-images.sh [--check-only]'; exit 2 ;; esac
sha256sum -c CONTENT_SHA256SUMS
task_tmp=$(mktemp -d)
trap 'rm -rf -- "$task_tmp"' EXIT
ctr -n k8s.io content ls -q | LC_ALL=C sort -u > "$task_tmp/available"
LC_ALL=C sort -u required-base-content.txt > "$task_tmp/required"
LC_ALL=C comm -23 "$task_tmp/required" "$task_tmp/available" > "$task_tmp/missing"
if [[ -s "$task_tmp/missing" ]]; then
    echo 'STOP: base image content is missing. Import the existing portal r7 and user center r5 releases on this node first.'
    cat "$task_tmp/missing"
    exit 1
fi
if [[ "${1:-}" == "--check-only" ]]; then
    echo 'PASS: archive checksums and base content verified.'
    exit 0
fi
ctr -n k8s.io images import --local --platform linux/amd64 --label io.cri-containerd.image=managed images.oci.tar
ctr -n k8s.io images ls > "$task_tmp/images"
while IFS=$'\t' read -r task_image task_digest; do
    actual=$(awk -v image="$task_image" '$1==image {print $3}' "$task_tmp/images")
    [[ "$actual" == "$task_digest" ]] || { echo "STOP: image digest mismatch for $task_image"; exit 1; }
done < expected-images.tsv
echo 'PASS: both R8 images imported and verified. Ready for deployment from control node.'
