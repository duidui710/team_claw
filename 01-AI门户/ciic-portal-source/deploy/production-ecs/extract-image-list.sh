#!/usr/bin/env bash
set -Eeuo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.."
PAYLOAD="$PWD/.deploy/production-k8s-20261023/payload"
BUILD_CONTAINER=$1
docker exec "$BUILD_CONTAINER" rpm --import /payload/rpms/kubernetes-repo.key
docker exec "$BUILD_CONTAINER" rpm --checksig /payload/rpms/kubeadm-1.36.5-150500.1.1.x86_64.rpm
docker exec "$BUILD_CONTAINER" rpm2cpio /payload/rpms/kubeadm-1.36.5-150500.1.1.x86_64.rpm | python3 deploy/production-ecs/extract-kubeadm.py "$PAYLOAD/tools/kubeadm-rpm"
"$PAYLOAD/tools/kubeadm-rpm" config images list --kubernetes-version v1.36.5 > "$PAYLOAD/k8s-images.txt"
bash deploy/production-ecs/fetch-images.sh
