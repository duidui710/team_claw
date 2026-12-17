#!/usr/bin/env bash
set -euo pipefail

KIND_CLUSTER_NAME="mateclaw-local"
KIND_NODE_IMAGE="kindest/node:v1.30.13"
KIND_NODE_SOURCE_IMAGE="m.daocloud.io/docker.io/kindest/node:v1.30.13"
KIND_NODE_DIGEST="sha256:397209b3d947d154f6641f2d0ce8d473732bd91c87d9575ade99049aa33cd648"
SERVER_IMAGE="registry.example.com/mateclaw/mateclaw-server:1.8.0-polardbx"
SEARXNG_IMAGE="registry.example.com/mateclaw/searxng:2026.7.28"
MYSQL_IMAGE="mysql:8.0"

docker info >/dev/null
kind version
kubectl version --client
bash scripts/local-k8s-keepalive.sh start

docker build --platform linux/amd64 \
  --provenance=false \
  --build-arg RUNTIME_BASE_IMAGE=maven:3.9-eclipse-temurin-21 \
  --build-arg MAVEN_FLAGS=-Paliyun-first \
  --build-arg MAVEN_VERIFY_FLAGS=-DskipTests \
  --build-arg NPM_REGISTRY=https://registry.npmmirror.com \
  -f mateclaw-server/Dockerfile \
  -t "${SERVER_IMAGE}" .

docker build --platform linux/amd64 \
  --provenance=false \
  -f docker/searxng/Dockerfile \
  -t "${SEARXNG_IMAGE}" docker/searxng

docker build --platform linux/amd64 \
  --provenance=false \
  -f deploy/k8s-local/mysql.Dockerfile \
  -t "${MYSQL_IMAGE}" deploy/k8s-local
docker pull "${KIND_NODE_SOURCE_IMAGE}"
docker image inspect "${KIND_NODE_SOURCE_IMAGE}" --format '{{join .RepoDigests "\n"}}' \
  | grep -Fq "@${KIND_NODE_DIGEST}"
docker tag "${KIND_NODE_SOURCE_IMAGE}" "${KIND_NODE_IMAGE}"

if ! kind get clusters | grep -Fxq "${KIND_CLUSTER_NAME}"; then
  kind create cluster \
    --name "${KIND_CLUSTER_NAME}" \
    --image "${KIND_NODE_IMAGE}" \
    --config deploy/k8s-local/kind-config.yaml
fi

kind load docker-image --name "${KIND_CLUSTER_NAME}" \
  "${SERVER_IMAGE}" "${SEARXNG_IMAGE}" "${MYSQL_IMAGE}"
kubectl config use-context "kind-${KIND_CLUSTER_NAME}"
kubectl apply -k deploy/k8s-local

kubectl -n mateclaw rollout status deployment/mateclaw-mysql --timeout=5m
kubectl -n mateclaw rollout status deployment/mateclaw-searxng --timeout=5m
kubectl -n mateclaw rollout status deployment/mateclaw-server --timeout=10m

kubectl -n mateclaw get pods -o wide
kubectl -n mateclaw get services
curl --fail --silent --show-error http://localhost:18080/actuator/health
printf '\nMateClaw local Kubernetes smoke test passed: http://localhost:18080\n'
