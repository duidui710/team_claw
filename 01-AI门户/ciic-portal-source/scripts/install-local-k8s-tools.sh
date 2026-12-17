#!/usr/bin/env bash
set -euo pipefail

tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

curl -fsSLo "$tmp_dir/kubectl" \
  https://dl.k8s.io/release/v1.30.13/bin/linux/amd64/kubectl
curl -fsSLo "$tmp_dir/kubectl.sha256" \
  https://dl.k8s.io/release/v1.30.13/bin/linux/amd64/kubectl.sha256
echo "$(cat "$tmp_dir/kubectl.sha256")  $tmp_dir/kubectl" | sha256sum --check

curl -fsSLo "$tmp_dir/kind" \
  https://kind.sigs.k8s.io/dl/v0.29.0/kind-linux-amd64
curl -fsSLo "$tmp_dir/kind.sha256sum" \
  https://github.com/kubernetes-sigs/kind/releases/download/v0.29.0/kind-linux-amd64.sha256sum
echo "$(cut -d ' ' -f1 "$tmp_dir/kind.sha256sum")  $tmp_dir/kind" | sha256sum --check

sudo -n install -m 0755 "$tmp_dir/kubectl" /usr/local/bin/kubectl
sudo -n install -m 0755 "$tmp_dir/kind" /usr/local/bin/kind

kubectl version --client
kind version
