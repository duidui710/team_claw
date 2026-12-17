#!/usr/bin/env bash
# Explicitly authorized provisional network trial, NOT network approval.
# Upload this standalone file to /data; do not modify the verified release files.
set -Eeuo pipefail
trap 'echo "INITIALIZATION_STOPPED line=${LINENO}. Preserve the error; do not reset, delete data, or rerun blindly." >&2' ERR
[[ ${EUID} -eq 0 && $(hostnamectl --static) == mateclaw-prod-control ]]
ip -4 -o addr show dev eth0 | grep -Fq '10.13.7.213/'
[[ ${ACCEPT_UNVERIFIED_CIDR_RISK:-} == yes ]] || {
  echo 'STOP: this is a provisional trial with unverified corporate CIDRs.'
  echo 'Explicit acceptance: ACCEPT_UNVERIFIED_CIDR_RISK=yes bash /data/init-control-provisional.sh'
  exit 1
}
mountpoint -q /data
systemctl is-active --quiet containerd
[[ $(stat -fc %T /sys/fs/cgroup) == cgroup2fs ]]
[[ ! -e /etc/kubernetes/admin.conf && ! -e /etc/kubernetes/manifests/kube-apiserver.yaml && ! -e /var/lib/kubelet/config.yaml ]] || {
  echo 'STOP: full or partial cluster state found. Review before proceeding.'
  exit 1
}
cd /data/k8s-production-1.36.5-linux-amd64
sha256sum --check --strict SHA256SUMS
kubeadm config validate --config kubeadm-init.yaml

# Record uncertainty rather than incorrectly treating default routing as approval.
umask 077
printf '%s\n' 'STATUS=PROVISIONAL_NETWORK_UNVERIFIED' 'POD_CIDR=192.168.0.0/16' 'SERVICE_CIDR=10.96.0.0/12' 'User authorized a trial; corporate network overlap has not been ruled out.' 'Do not bind the production database or expose the portal as part of this trial.' > /data/mateclaw-network-status.txt
mkdir -p /data/etcd
kubeadm init --config kubeadm-init.yaml
mkdir -p /root/.kube
install -m 0600 /etc/kubernetes/admin.conf /root/.kube/config
kubectl create -f manifests/calico.yaml
echo 'PROVISIONAL_CONTROL_INITIALIZED 10.13.7.213'
echo 'Corporate network ranges remain unverified. No production database or application was configured.'
echo 'Keep the join token and admin.conf private. Do not paste them in chat or Git.'
kubectl get nodes -o wide
