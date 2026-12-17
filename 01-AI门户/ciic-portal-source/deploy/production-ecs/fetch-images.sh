#!/usr/bin/env bash
set -Eeuo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.."
PAYLOAD="$PWD/.deploy/production-k8s-20261023/payload"
while IFS= read -r image; do
  if ! docker image inspect "$image" >/dev/null 2>&1; then
    if [[ "$image" == registry.k8s.io/* ]]; then
      tail=${image#registry.k8s.io/}
      source="registry.cn-hangzhou.aliyuncs.com/google_containers/${tail#coredns/}"
    else
      source="m.daocloud.io/${image}"
      [[ "$image" == */*/* ]] || source="m.daocloud.io/docker.io/${image}"
    fi
    if timeout 150 docker pull --platform linux/amd64 "$source"; then
      docker tag "$source" "$image"
    else
      timeout 150 docker pull --platform linux/amd64 "$image"
    fi
  fi
  [[ $(docker image inspect "$image" --format '{{.Architecture}}') == amd64 ]]
done < <(cat "$PAYLOAD/k8s-images.txt" "$PAYLOAD/calico-images.txt" | sort -u)
mapfile -t IMAGES < <(cat "$PAYLOAD/k8s-images.txt" "$PAYLOAD/calico-images.txt" | sort -u)
docker image save -o "$PAYLOAD/images/cluster-images.tar" "${IMAGES[@]}"
docker image inspect "${IMAGES[@]}" > "$PAYLOAD/image-provenance.json"
echo CLUSTER_IMAGES_EXPORTED
