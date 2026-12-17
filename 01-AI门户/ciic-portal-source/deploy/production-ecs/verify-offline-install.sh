#!/usr/bin/env bash
# Only in a disposable, network-disabled Alibaba Linux build container.
set -Eeuo pipefail
rpm --import /payload/rpms/kubernetes-repo.key /payload/os-repo-keys/ALINUX3.asc
dnf --disablerepo='*' --repofrompath=mateclaw-offline,file:///payload/repo --setopt=mateclaw-offline.gpgcheck=True --setopt=install_weak_deps=False install -y kubeadm-1.36.5-150500.1.1.x86_64 kubelet-1.36.5-150500.1.1.x86_64 kubectl-1.36.5-150500.1.1.x86_64 cri-tools-1.36.0-150500.1.1.x86_64 conntrack-tools socat ethtool iproute iptables ebtables ipset util-linux libseccomp tar
kubeadm version -o short
kubelet --version
kubectl version --client=true
crictl --version
printf '%s\n' 'Actual RPM installation in network-disabled pinned Alibaba Cloud Linux 3 container: PASS' 'kubeadm/kubelet/kubectl/crictl version commands: PASS' 'Not a booted node or live cluster test.' > /payload/offline-install-verification.txt
