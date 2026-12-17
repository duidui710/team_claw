#!/usr/bin/env python3
"""Package credential-free initial portal deployment files with LF checksums."""
import hashlib
import zipfile
from pathlib import Path

root = Path(__file__).resolve().parents[2]
source = root / 'deploy/production-ecs/portal-launch'
out = root / '.deploy/portal-launch-20261026'
out.mkdir(parents=True, exist_ok=True)
names = ('start-portal.sh', 'portal-storage.yaml', 'portal-deployment.yaml', 'portal-service.yaml', 'README-PORTAL-LAUNCH.txt')
for name in names:
    (out / name).write_text((source / name).read_text(encoding='utf-8'), encoding='utf-8', newline='\n')
manifest = 'PORTAL-LAUNCH-SHA256SUMS'
(out / manifest).write_text(''.join(hashlib.sha256((out / name).read_bytes()).hexdigest() + '  ' + name + '\n' for name in names), encoding='ascii', newline='\n')
for name in names + (manifest,):
    assert b'\r' not in (out / name).read_bytes()
archive = out.with_suffix('.zip')
with zipfile.ZipFile(archive, 'w', compression=zipfile.ZIP_DEFLATED) as target:
    for name in names + (manifest,):
        target.write(out / name, out.name + '/' + name)
with zipfile.ZipFile(archive) as target:
    assert target.testzip() is None
print(str(archive))
print('BYTES=' + str(archive.stat().st_size))
print('SHA256=' + hashlib.sha256(archive.read_bytes()).hexdigest())
