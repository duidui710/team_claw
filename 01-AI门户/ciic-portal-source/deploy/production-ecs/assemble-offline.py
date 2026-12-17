#!/usr/bin/env python3
"""Assemble only after dependency and runtime verification have completed."""
import hashlib
import json
import shutil
import subprocess
import tarfile
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / '.deploy/production-k8s-20261023/payload'
OUTPUT = ROOT / '.deploy/production-k8s-20261026'
NAME = 'k8s-production-1.36.5-linux-amd64'
DEST = OUTPUT / NAME

def digest(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()

for name in ('dependency-verification.txt', 'runtime-verification.txt', 'offline-install-verification.txt'):
    if not (SOURCE / name).is_file() or 'PASS' not in (SOURCE / name).read_text():
        raise RuntimeError('Missing verification: ' + name)
if not list((SOURCE / 'repo/repodata').glob('*primary.xml.gz')):
    raise RuntimeError('Missing local RPM repository metadata')
expected_images = set((SOURCE / 'k8s-images.txt').read_text().splitlines() + (SOURCE / 'calico-images.txt').read_text().splitlines())
with tarfile.open(SOURCE / 'images/cluster-images.tar') as image_archive:
    manifests = json.load(image_archive.extractfile('manifest.json'))
    actual_images = {tag for manifest in manifests for tag in manifest.get('RepoTags', [])}
    if not expected_images.issubset(actual_images):
        raise RuntimeError('Missing cluster images in archive: ' + str(expected_images - actual_images))
    for manifest in manifests:
        config = json.load(image_archive.extractfile(manifest['Config']))
        if config['architecture'] != 'amd64' or config['os'] != 'linux':
            raise RuntimeError('Incorrect image platform')
        for layer in manifest['Layers']:
            image_archive.getmember(layer)

locked = {
    'containerd-static-2.2.8-linux-amd64.tar.gz': '7e1678191f637fc5d8cfd514d1648ed66cee39cb3012f9f603a5b63eae4ddfc9',
    'runc.amd64': '599f6f94ff8c5057241eff0d54c3c74f95c34935b6457b33fe545defc61e9488',
    'cni-plugins-linux-amd64-v1.9.1.tgz': 'b98f74a0f8522f0a83867178729c1aa70f2158f90c45a2ca8fa791db1c76b303',
}
for name, sha in locked.items():
    if digest(SOURCE / 'downloads' / name) != sha:
        raise RuntimeError('Release input digest mismatch: ' + name)
if DEST.exists():
    raise RuntimeError('Refusing to overwrite an existing release directory')
DEST.mkdir(parents=True)
for directory in ('repo', 'images', 'manifests', 'os-repo-keys'):
    shutil.copytree(SOURCE / directory, DEST / directory)
(DEST / 'rpms').mkdir()
shutil.copy2(SOURCE / 'rpms/kubernetes-repo.key', DEST / 'rpms/kubernetes-repo.key')
(DEST / 'downloads').mkdir()
for name in locked:
    shutil.copy2(SOURCE / 'downloads' / name, DEST / 'downloads' / name)
for name in ('k8s-images.txt', 'calico-images.txt', 'image-provenance.json', 'release-inputs.json', 'runtime-verification.txt', 'dependency-verification.txt', 'offline-install-verification.txt'):
    shutil.copy2(SOURCE / name, DEST / name)
inputs = json.loads((DEST / 'release-inputs.json').read_text())
inputs.pop('downloads/containerd-2.2.8-linux-amd64.tar.gz', None)
inputs['containerd/containerd'] = {'tag': 'v2.2.8', 'api': 'https://api.github.com/repos/containerd/containerd/releases/tags/v2.2.8', 'asset': 'containerd-static-2.2.8-linux-amd64.tar.gz', 'asset_digest': 'sha256:' + locked['containerd-static-2.2.8-linux-amd64.tar.gz']}
(DEST / 'release-inputs.json').write_text(json.dumps(inputs, indent=2) + '\n')
for name in ('install-node.sh', 'init-control.sh', 'kubeadm-init.yaml'):
    source = ROOT / 'deploy/production-ecs' / name
    target = DEST / name
    target.write_text(source.read_text(), newline='\n')
    if name.endswith('.sh'):
        subprocess.run(['bash', '-n', str(target)], check=True)
        target.chmod(0o755)
(DEST / 'README.txt').write_text((ROOT / 'deploy/production-ecs/INSTALL.txt').read_text(), newline='\n')
(DEST / 'BUILD-INFO.json').write_text(json.dumps({
    'assembled_at': datetime.now().astimezone().isoformat(),
    'platform': 'linux/amd64',
    'versions': {'kubernetes': '1.36.5', 'containerd': '2.2.8 static', 'runc': '1.5.2', 'cni': '1.9.1', 'calico': '3.33.0'},
    'scope': 'Cluster installation only; no application, database, credentials or recovery SQL.',
    'checked': ['RPM GPG signatures and empty-installroot offline transaction test', 'runtime binaries and configuration load on pinned Alibaba Linux 3', 'kubeadm initialization schema', 'image archive target tags/platform and layer existence'],
    'not_checked': ['Live ECS cluster installation', 'production security groups and corporate network ranges', 'vendor image signatures or full image vulnerability scan'],
    'runtime_sha256': locked,
}, indent=2) + '\n')
checksums = {str(path.relative_to(DEST)).replace('\\', '/'): digest(path) for path in sorted(DEST.rglob('*')) if path.is_file()}
(DEST / 'SHA256SUMS').write_text(''.join(f'{sha}  {name}\n' for name, sha in checksums.items()))
archive = OUTPUT / (NAME + '.tar.gz')
with tarfile.open(archive, 'w:gz', compresslevel=3) as tar:
    tar.add(DEST, arcname=NAME)
# Reopen the completed archive and verify the actual delivered file bytes.
with tarfile.open(archive, 'r:gz') as tar:
    for member in tar:
        if member.isfile() and member.name != NAME + '/SHA256SUMS':
            relative = member.name[len(NAME) + 1:]
            h = hashlib.sha256()
            with tar.extractfile(member) as stream:
                for chunk in iter(lambda: stream.read(1024 * 1024), b''):
                    h.update(chunk)
            if h.hexdigest() != checksums[relative]:
                raise RuntimeError('Archive file mismatch: ' + relative)
sha = digest(archive)
(OUTPUT / (archive.name + '.sha256')).write_text(f'{sha}  {archive.name}\n')
print('VERIFIED_OFFLINE_BUNDLE', archive)
print('bytes=' + str(archive.stat().st_size))
print('sha256=' + sha)
