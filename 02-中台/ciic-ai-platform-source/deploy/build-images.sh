#!/usr/bin/env bash
# Build the three platform images; official Higress has its own mirror_images.py.
set -euo pipefail
usage() {
  cat <<'HELP'
Usage: deploy/build-images.sh {load|archive|push} LINUX_PLATFORM IMAGE_PREFIX TAG NEW_OUTPUT_DIR

Required environment (approved bases, target CPU architecture):
  JAVA_BASE     Java 21 runtime image
  PYTHON_BASE   Python 3.12 image with collector/requirements.txt installed
  WEB_BASE      Nginx image with /docker-entrypoint.sh and envsubst

One architecture per run: linux/amd64 or linux/arm64. IMAGE_PREFIX is the repository
prefix, e.g. ai-platform-local or registry.example/ai-platform. Use a versioned TAG.
load: build into local Docker; archive: also save all three images for docker load;
push: publish directly to an authenticated registry (all base refs must pin digests).
No deployment is performed. Output includes image names and build metadata.
HELP
}
if [[ $# == 1 && ( $1 == -h || $1 == --help ) ]]; then usage; exit 0; fi
[[ $# == 5 ]] || { usage >&2; exit 2; }
mode=$1 platform=$2 prefix=$3 tag=$4 output=$5
case "$mode" in load|archive|push) ;; *) usage >&2; exit 2 ;; esac
case "$platform" in linux/amd64|linux/arm64) ;; *) usage >&2; exit 2 ;; esac
[[ $prefix =~ ^[a-z0-9]+([._:-][a-z0-9]+)*(/[a-z0-9]+([._-][a-z0-9]+)*)*$ && $tag =~ ^[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}$ && $tag != latest ]] || {
  echo 'Invalid IMAGE_PREFIX or TAG (do not use latest).' >&2; exit 2;
}
[[ $output != -* && ! -e $output && ! -L $output ]] || { echo 'Use a new output directory.' >&2; exit 2; }
: "${JAVA_BASE:?Set JAVA_BASE (approved Java 21 runtime)}"
: "${PYTHON_BASE:?Set PYTHON_BASE (approved Python 3.12 collector base)}"
: "${WEB_BASE:?Set WEB_BASE (approved Nginx base)}"
if [[ $mode == push ]]; then
  host=${prefix%%/*}
  [[ $prefix == */* && ( $host == *.* || $host == *:* || $host == localhost ) ]] || {
    echo 'Push requires an explicit registry in IMAGE_PREFIX.' >&2; exit 2;
  }
  for base in "$JAVA_BASE" "$PYTHON_BASE" "$WEB_BASE"; do
    [[ $base =~ @sha256:[0-9a-f]{64}$ ]] || { echo 'Push requires digest-pinned base images.' >&2; exit 2; }
  done
fi
for tool in docker mvn npm python3.12; do command -v "$tool" >/dev/null || { echo "Missing tool: $tool" >&2; exit 2; }; done
docker buildx version >/dev/null
mkdir -p -- "$(dirname -- "$output")"
mkdir -- "$output"
output=$(cd -- "$output" && pwd -P)
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
cd -- "$root"
# Do not package stale dist or JARs. The standard build includes Maven and frontend tests.
(cd ai-platform-backend && mvn -B clean package)
(cd ai-platform-frontend && npm ci && npm test && npm run build)
python3.12 -B ai-platform-backend/scripts/release.py contexts "$output/contexts"
exporter=--load
[[ $mode != push ]] || exporter=--push
build() {
  local component=$1 base=$2 dockerfile=$3
  local context="$output/contexts/$component"
  docker buildx build --platform "$platform" "$exporter" \
    --build-arg "$base" -f "$context/$dockerfile" --tag "$prefix/$component:$tag" \
    --metadata-file "$output/$component.json" "$context"
}
build backend "JAVA_IMAGE=$JAVA_BASE" Dockerfile
build collector "PYTHON_IMAGE=$PYTHON_BASE" Dockerfile
build frontend "WEB_IMAGE=$WEB_BASE" deploy/Dockerfile
if [[ $mode == archive ]]; then
  docker image save --platform "$platform" -o "$output/platform-images.tar" \
    "$prefix/backend:$tag" "$prefix/collector:$tag" "$prefix/frontend:$tag"
fi
python3.12 - "$output" "$mode" "$platform" "$prefix" "$tag" <<'PY'
import hashlib
import json
import re
import sys
from pathlib import Path

out, mode, platform, prefix, tag = sys.argv[1:]
out = Path(out)
images = {}
for name in ('backend', 'collector', 'frontend'):
    info = json.loads((out / f'{name}.json').read_text())
    repository = f'{prefix}/{name}'
    image = {'tag': f'{repository}:{tag}'}
    if mode == 'push':
        digest = info.get('containerimage.digest', '')
        if not re.fullmatch(r'sha256:[0-9a-f]{64}', digest):
            raise SystemExit(f'Missing pushed registry digest for {name}')
        image['deploymentImage'] = f'{repository}@{digest}'
    images[name] = image
manifest = {'mode': mode, 'platform': platform, 'images': images}
if mode == 'archive':
    archive = out / 'platform-images.tar'
    with archive.open('rb') as source:
        digest = hashlib.file_digest(source, 'sha256').hexdigest()
    (out / 'platform-images.tar.sha256').write_text(f'{digest}  {archive.name}\n')
(out / 'images.json').write_text(json.dumps(manifest, indent=2) + '\n')
PY
printf 'Completed %s: %s/images.json\n' "$mode" "$output"
