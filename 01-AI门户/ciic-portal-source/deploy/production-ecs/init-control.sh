#!/usr/bin/env bash
set -Eeuo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
[[ ${EUID} -eq 0 && $(hostnamectl --static) == mateclaw-prod-control ]]
ip -4 -o addr show dev eth0 | grep -Fq '10.13.7.213/'
[[ ! -e /etc/kubernetes/admin.conf ]] || { echo 'Existing cluster; do not initialize twice.'; exit 1; }
mountpoint -q /data
sha256sum --check --strict SHA256SUMS
# Explicit confirmation is required for the company-wide network ranges, which
# cannot be established from a node's directly connected route alone.
[[ ${NETWORK_RANGES_APPROVED:-} == yes ]] || { echo 'STOP: confirm Pod 192.168.0.0/16 and Service 10.96.0.0/12 do not overlap company networks; then set NETWORK_RANGES_APPROVED=yes.'; exit 1; }
mkdir -p /data/etcd
kubeadm init --config kubeadm-init.yaml
mkdir -p /root/.kube
install -m 0600 /etc/kubernetes/admin.conf /root/.kube/config
kubectl create -f manifests/calico.yaml
echo 'Control plane initialized. Use the kubeadm join command printed above on the two workers.'
echo 'Do not share the join token or admin.conf in chat or Git.'
kubectl get nodes -o wide
