#!/usr/bin/env bash
# Executed only in the Alibaba Cloud Linux 3 build container.
set -Eeuo pipefail
if [[ -d /seed-cache ]]; then
  cp -r /seed-cache/. /var/cache/dnf/
fi
sed -i 's#http://mirrors.aliyun.com/#https://mirrors.aliyun.com/#g' /etc/yum.repos.d/*.repo
dnf() { command dnf --setopt=timeout=20 --setopt=retries=2 --disablerepo='*' --enablerepo=alinux3-os --enablerepo=alinux3-module --enablerepo=kubernetes-production-build "$@"; }
printf '%s\n' '[kubernetes-production-build]' 'name=Kubernetes v1.36 RPMs' 'baseurl=https://mirrors.aliyun.com/kubernetes-new/core/stable/v1.36/rpm/' 'enabled=1' 'gpgcheck=1' 'gpgkey=file:///payload/rpms/kubernetes-repo.key' > /etc/yum.repos.d/mateclaw-k8s-build.repo
dnf install -y dnf-plugins-core createrepo_c
rpm --import /payload/rpms/kubernetes-repo.key
rpm --checksig /payload/rpms/*.rpm
cp /payload/rpms/*.rpm /payload/os-rpms/
# Installing only kubeadm in this disposable build container permits querying the
# exact image list; it never initializes a cluster or touches the build host.
dnf install -y /payload/rpms/kubeadm-*.rpm
kubeadm config images list --kubernetes-version v1.36.5 > /payload/k8s-images.txt
dnf download --arch=x86_64,noarch --resolve --alldeps --destdir /payload/os-rpms conntrack-tools socat ethtool iproute iptables ebtables ipset util-linux libseccomp tar
# Resolve the Kubernetes RPM closure as well. Repository config is generated only
# in the disposable build container, and GPG verification stays enabled.
printf '%s\n' '[kubernetes-production-build]' 'name=Kubernetes v1.36 RPMs' 'baseurl=https://mirrors.aliyun.com/kubernetes-new/core/stable/v1.36/rpm/' 'enabled=1' 'gpgcheck=1' 'gpgkey=file:///payload/rpms/kubernetes-repo.key' > /etc/yum.repos.d/mateclaw-k8s-build.repo
dnf download --arch=x86_64,noarch --resolve --alldeps --destdir /payload/os-rpms kubeadm-1.36.5-150500.1.1.x86_64 kubelet-1.36.5-150500.1.1.x86_64 kubectl-1.36.5-150500.1.1.x86_64
mkdir -p /payload/os-repo-keys
rpm -q --qf '%{DESCRIPTION}\n' gpg-pubkey-cac33616-5fb603a2 > /payload/os-repo-keys/ALINUX3.asc
mkdir -p /payload/repo
cp -u /payload/rpms/*.rpm /payload/os-rpms/*.rpm /payload/repo/
rpm --checksig /payload/repo/*.rpm
createrepo_c /payload/repo
# Verify the entire set using an isolated empty installroot, rather than letting
# the builder image's preinstalled packages hide missing offline dependencies.
mkdir -p /tmp/mateclaw-verify-root
rpm --root /tmp/mateclaw-verify-root --initdb
rpm --root /tmp/mateclaw-verify-root --import /payload/rpms/kubernetes-repo.key /payload/os-repo-keys/ALINUX3.asc
command dnf --installroot=/tmp/mateclaw-verify-root --releasever=3 --disablerepo='*' --repofrompath=mateclaw-offline,file:///payload/repo --setopt=mateclaw-offline.gpgcheck=True --setopt=install_weak_deps=False --setopt=tsflags=test install -y kubeadm-1.36.5-150500.1.1.x86_64 kubelet-1.36.5-150500.1.1.x86_64 kubectl-1.36.5-150500.1.1.x86_64 conntrack-tools socat ethtool iproute iptables ebtables ipset util-linux libseccomp tar
printf '%s\n' 'Offline empty-installroot RPM transaction test: PASS' 'Source: pinned Alibaba Cloud Linux 3 build image, x86_64/noarch only.' > /payload/dependency-verification.txt
