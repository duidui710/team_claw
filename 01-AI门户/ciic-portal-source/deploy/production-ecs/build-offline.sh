#!/usr/bin/env bash
# Build locally in WSL. Never run this file on production ECS.
set -Eeuo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.."
ROOT=$PWD
OUT="$ROOT/.deploy/production-k8s-20261023"
PAYLOAD="$OUT/payload"
mkdir -p "$PAYLOAD/os-rpms" "$PAYLOAD/images"
mkdir -p "$OUT/dnf-cache"
python3 deploy/production-ecs/build-payload.py
docker run --rm --platform linux/amd64 -v mateclaw-prod-build-dnf:/var/cache/dnf -v "$OUT/dnf-cache:/seed-cache:ro" -v "$PAYLOAD:/payload" -v "$ROOT/deploy/production-ecs/resolve-dependencies.sh:/resolve-dependencies.sh:ro" registry.cn-hangzhou.aliyuncs.com/alinux/alinux3@sha256:b13ee33ddf5cb046c23e2a5573ca04bd09bbb5afe55487d2a6055a496f2e8bba bash /resolve-dependencies.sh
while IFS= read -r image; do
  if ! docker image inspect "$image" >/dev/null 2>&1; then
    if [[ "$image" == registry.k8s.io/* ]]; then
      tail=${image#registry.k8s.io/}
      source="registry.cn-hangzhou.aliyuncs.com/google_containers/${tail#coredns/}"
    else
      source="m.daocloud.io/${image}"
      [[ "$image" == */*/* ]] || source="m.daocloud.io/docker.io/${image}"
    fi
    if ! docker pull --platform linux/amd64 "$image"; then
      docker pull --platform linux/amd64 "$source"
      docker tag "$source" "$image"
    fi
  fi
  [[ $(docker image inspect "$image" --format '{{.Architecture}}') == amd64 ]]
done < <(cat "$PAYLOAD/k8s-images.txt" "$PAYLOAD/calico-images.txt" | sort -u)
mapfile -t IMAGES < <(cat "$PAYLOAD/k8s-images.txt" "$PAYLOAD/calico-images.txt" | sort -u)
docker image save -o "$PAYLOAD/images/cluster-images.tar" "${IMAGES[@]}"
docker image inspect "${IMAGES[@]}" > "$PAYLOAD/image-provenance.json"
echo 'Downloads and image export finished. Installer assembly and verification still required.'
