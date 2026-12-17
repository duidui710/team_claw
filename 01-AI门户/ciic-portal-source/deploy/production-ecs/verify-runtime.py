#!/usr/bin/env python3
"""Check binaries and config in the pinned Alibaba Linux 3 image, offline."""
import subprocess
import tarfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PAYLOAD = ROOT / '.deploy/production-k8s-20261023/payload'
tools = PAYLOAD / 'tools/runtime-check'
tools.mkdir(parents=True, exist_ok=True)
with tarfile.open(PAYLOAD / 'downloads/containerd-static-2.2.8-linux-amd64.tar.gz') as archive:
    for name in ('bin/containerd', 'bin/ctr', 'bin/containerd-shim-runc-v2'):
        entry = archive.extractfile(name)
        if entry is None:
            raise RuntimeError('Missing runtime binary ' + name)
        target = tools / Path(name).name
        target.write_bytes(entry.read())
        target.chmod(0o755)
source = (ROOT / 'deploy/production-ecs/install-node.sh').read_text()
config = source.split('cat > /etc/containerd/config.toml <<EOF\n', 1)[1].split('\nEOF', 1)[0]
pause = next(line for line in (PAYLOAD / 'k8s-images.txt').read_text().splitlines() if '/pause:' in line)
(tools / 'containerd.toml').write_text(config.replace('$PAUSE_IMAGE', pause) + '\n')
base = ['docker', 'run', '--rm', '--network', 'none', '--read-only', '-v', str(PAYLOAD) + ':/payload:ro', 'registry.cn-hangzhou.aliyuncs.com/alinux/alinux3@sha256:b13ee33ddf5cb046c23e2a5573ca04bd09bbb5afe55487d2a6055a496f2e8bba']
for args in [
    ['/payload/tools/runtime-check/containerd', '--version'],
    ['/payload/tools/runtime-check/ctr', '--version'],
    ['/payload/downloads/runc.amd64', '--version'],
    ['/payload/tools/runtime-check/containerd', '--config', '/payload/tools/runtime-check/containerd.toml', 'config', 'dump'],
]:
    subprocess.run(base + args, check=True)
(PAYLOAD / 'runtime-verification.txt').write_text('Pinned Alibaba Cloud Linux 3, network disabled: containerd/ctr/runc version checks and containerd config dump PASS.\nNot a live container runtime or Kubernetes cluster test.\n')
