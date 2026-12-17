#!/usr/bin/env bash
# Run only from the verified, assembled production cluster bundle.
set -Eeuo pipefail
trap 'echo "INSTALLATION_STOPPED line=${LINENO}. Preserve output; do not reset or reformat." >&2' ERR
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
[[ ${EUID} -eq 0 && $(uname -m) == x86_64 ]] || exit 1
sha256sum --check --strict SHA256SUMS
mountpoint -q /data
[[ $(stat -fc %T /sys/fs/cgroup) == cgroup2fs ]] || { echo 'STOP: cgroup v2 is required. Review boot configuration before continuing; do not blindly reboot.'; exit 1; }
[[ $(timedatectl show -p NTPSynchronized --value) == yes ]]
[[ -z $(swapon --noheadings --show) ]]
[[ ! -e /etc/kubernetes/admin.conf && ! -e /etc/kubernetes/kubelet.conf ]] || { echo 'STOP: existing cluster.'; exit 1; }
[[ ! -e /etc/containerd/config.toml ]] || { echo 'STOP: existing containerd config. Review partial/previous installation.'; exit 1; }
if systemctl is-active --quiet firewalld; then
  echo 'STOP: firewalld is active. Coordinate host firewall policy first; this script will not disable it.'
  exit 1
fi
if command -v getenforce >/dev/null && [[ $(getenforce) == Enforcing ]]; then
  echo 'STOP: SELinux is enforcing. A reviewed runtime policy is required; this script will not disable it.'
  exit 1
fi
NODE_IP=$(ip -4 -o addr show dev eth0 scope global | awk '{split($4,a,"/"); print a[1]}')
case "$NODE_IP:$(hostnamectl --static)" in
  10.13.7.213:mateclaw-prod-control|10.13.7.214:mateclaw-prod-worker1|10.13.7.215:mateclaw-prod-worker2) ;;
  *) echo 'STOP: production IP/hostname mismatch.'; exit 1 ;;
esac
for binary in containerd kubeadm kubelet docker; do
  if command -v "$binary" >/dev/null 2>&1; then
    echo "STOP: existing $binary. Review before rerunning."
    exit 1
  fi
done
for image in $(cat k8s-images.txt calico-images.txt); do
  grep -Fq "$image" image-provenance.json || { echo "STOP: missing image provenance: $image"; exit 1; }
done
PAUSE_IMAGE=$(grep '/pause:' k8s-images.txt)
[[ -n "$PAUSE_IMAGE" ]]

# Only trust payloads that passed the bundle checks; keep RPM signature validation.
rpm --import rpms/kubernetes-repo.key os-repo-keys/*
rpm --checksig repo/*.rpm
# Resolve only the requested packages from the local repository. Do not force
# installation/downgrade of every bundled base-system dependency on the server.
DNF_ARGS=(--disablerepo='*' "--repofrompath=mateclaw-offline,file://$PWD/repo" --setopt=mateclaw-offline.gpgcheck=True --setopt=install_weak_deps=False)
PACKAGES=(kubeadm-1.36.5-150500.1.1.x86_64 kubelet-1.36.5-150500.1.1.x86_64 kubectl-1.36.5-150500.1.1.x86_64 cri-tools-1.36.0-150500.1.1.x86_64 conntrack-tools socat ethtool iproute iptables ebtables ipset util-linux libseccomp tar)
TRANSACTION_LOG=$(mktemp /data/mateclaw-install-transaction.XXXXXX)
LC_ALL=C dnf "${DNF_ARGS[@]}" --setopt=tsflags=test install -y "${PACKAGES[@]}" | tee "$TRANSACTION_LOG"
if grep -Eiq '^[[:space:]]*(Downgrading|Downgrade|Removing|Remove)(:|[[:space:]])' "$TRANSACTION_LOG"; then
  echo "STOP: transaction would downgrade/remove installed packages. No RPM transaction executed. Log: $TRANSACTION_LOG"
  exit 1
fi
dnf "${DNF_ARGS[@]}" install -y "${PACKAGES[@]}"

tar -xzf downloads/containerd-static-2.2.8-linux-amd64.tar.gz -C /usr/local
install -m 0755 downloads/runc.amd64 /usr/local/sbin/runc
mkdir -p /opt/cni/bin /data/containerd /etc/containerd
tar -xzf downloads/cni-plugins-linux-amd64-*.tgz -C /opt/cni/bin
cat > /etc/containerd/config.toml <<EOF
version = 3
root = "/data/containerd"
state = "/run/containerd"
[grpc]
  address = "/run/containerd/containerd.sock"
[plugins.'io.containerd.cri.v1.images'.pinned_images]
  sandbox = "$PAUSE_IMAGE"
[plugins.'io.containerd.cri.v1.runtime'.containerd]
  default_runtime_name = "runc"
[plugins.'io.containerd.cri.v1.runtime'.containerd.runtimes.runc]
  runtime_type = "io.containerd.runc.v2"
[plugins.'io.containerd.cri.v1.runtime'.containerd.runtimes.runc.options]
  SystemdCgroup = true
EOF
cat > /etc/systemd/system/containerd.service <<'EOF'
[Unit]
Description=containerd container runtime
After=network.target local-fs.target
RequiresMountsFor=/data/containerd
[Service]
ExecStartPre=-/sbin/modprobe overlay
ExecStart=/usr/local/bin/containerd
Type=notify
Delegate=yes
KillMode=process
Restart=always
RestartSec=5
LimitNOFILE=1048576
LimitNPROC=infinity
LimitCORE=infinity
TasksMax=infinity
OOMScoreAdjust=-999
[Install]
WantedBy=multi-user.target
EOF
printf '%s\n' 'runtime-endpoint: unix:///run/containerd/containerd.sock' 'image-endpoint: unix:///run/containerd/containerd.sock' 'timeout: 10' > /etc/crictl.yaml
printf 'KUBELET_EXTRA_ARGS="--node-ip=%s"\n' "$NODE_IP" > /etc/sysconfig/kubelet
if systemctl is-active --quiet NetworkManager; then
  mkdir -p /etc/NetworkManager/conf.d
  [[ ! -e /etc/NetworkManager/conf.d/90-mateclaw-calico.conf ]]
  printf '%s\n' '[keyfile]' 'unmanaged-devices=interface-name:cali*;interface-name:tunl*;interface-name:vxlan.calico' > /etc/NetworkManager/conf.d/90-mateclaw-calico.conf
  nmcli general reload
fi
systemctl daemon-reload
systemctl enable --now containerd
systemctl enable kubelet
ctr --namespace k8s.io images import images/cluster-images.tar
while IFS= read -r image; do
  ctr --namespace k8s.io images list -q | grep -Fx "$image"
done < k8s-images.txt
crictl info >/dev/null
kubeadm version -o short
containerd --version
echo "NODE_INSTALLATION_OK $NODE_IP; cluster not initialized or joined yet."
