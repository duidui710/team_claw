#!/usr/bin/env bash
# Host preparation only. Does not install or initialize Kubernetes.
set -Eeuo pipefail
trap 'echo "Preparation stopped at line ${LINENO}. Keep this output; do not reset or format disks." >&2' ERR

[[ ${EUID} -eq 0 ]] || { echo 'Run as root.'; exit 1; }
[[ $(uname -m) == x86_64 ]] || { echo 'Expected x86_64.'; exit 1; }
grep -qE '^ID="?alinux"?$' /etc/os-release || { echo 'Expected Alibaba Cloud Linux.'; exit 1; }
mountpoint -q /data || { echo '/data must already be mounted.'; exit 1; }
[[ $(findmnt -n -o SOURCE --target /data) == /dev/vdb ]] || { echo 'Expected /dev/vdb mounted on /data.'; exit 1; }
[[ $(timedatectl show -p NTPSynchronized --value) == yes ]] || { echo 'Time is not synchronized.'; exit 1; }
[[ -z $(swapon --noheadings --show) ]] || { echo 'Swap is active; no automatic change made.'; exit 1; }
[[ ! -e /etc/kubernetes/admin.conf && ! -e /etc/kubernetes/kubelet.conf ]] || { echo 'Existing cluster configuration found; no changes made.'; exit 1; }

NODE_IP=$(ip -4 -o addr show dev eth0 scope global | awk '{split($4,a,"/"); print a[1]}')
case "$NODE_IP" in
  10.13.7.213) NODE_NAME=mateclaw-prod-control ;;
  10.13.7.214) NODE_NAME=mateclaw-prod-worker1 ;;
  10.13.7.215) NODE_NAME=mateclaw-prod-worker2 ;;
  *) echo 'This script is restricted to the three approved production IPs.'; exit 1 ;;
esac

# Refuse to overwrite runtime configuration from an unrecognized installation.
for runtime in kubeadm kubelet containerd docker; do
  if command -v "$runtime" >/dev/null 2>&1; then
    echo "Existing ${runtime} installation found; stop and review first."
    exit 1
  fi
done

BACKUP_DIR=$(mktemp -d /data/mateclaw-host-prep-backup.XXXXXX)
hostnamectl --static > "$BACKUP_DIR/hostname.before"
sysctl net.ipv4.ip_forward net.bridge.bridge-nf-call-iptables net.bridge.bridge-nf-call-ip6tables > "$BACKUP_DIR/sysctl.before" 2>&1 || true

# Test required modules before making persistent host changes.
modprobe overlay
modprobe br_netfilter
mkdir -p /etc/modules-load.d /etc/sysctl.d
for config in /etc/modules-load.d/90-mateclaw-k8s.conf /etc/sysctl.d/90-mateclaw-k8s.conf; do
  if [[ -e "$config" ]]; then
    cp -a "$config" "$BACKUP_DIR/$(basename "$config")"
  fi
done

printf '%s\n' overlay br_netfilter > /etc/modules-load.d/90-mateclaw-k8s.conf
printf '%s\n' 'net.ipv4.ip_forward = 1' 'net.bridge.bridge-nf-call-iptables = 1' 'net.bridge.bridge-nf-call-ip6tables = 1' > /etc/sysctl.d/90-mateclaw-k8s.conf
sysctl -p /etc/sysctl.d/90-mateclaw-k8s.conf
hostnamectl set-hostname "$NODE_NAME"

echo "HOST_PREPARATION_OK ${NODE_IP} ${NODE_NAME}"
echo "Backups: ${BACKUP_DIR}"
echo 'No packages installed; no disks formatted; firewall and SELinux unchanged.'
echo 'Kubernetes is NOT installed yet. Do not run the old test init-control.sh.'
