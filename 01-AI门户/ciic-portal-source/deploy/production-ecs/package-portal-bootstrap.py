#!/usr/bin/env python3
"""Produce a credential-free upload bundle; requires local JDK 21."""
import hashlib
import shutil
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'deploy/production-ecs/portal-bootstrap'
OUT = ROOT / '.deploy/portal-bootstrap-20261026'
OUT.mkdir(parents=True, exist_ok=True)
for name in ('DbPreflight.java', 'configmap.yaml', 'db-login-job.yaml', 'configure-production.sh', 'README.txt'):
    (OUT / name).write_text((SOURCE / name).read_text(encoding='utf-8'), encoding='utf-8', newline='\n')
jdk = ROOT / '.runtime/jdk21-build/jdk-21.0.8+9/bin'
subprocess.run([str(jdk / 'javac.exe'), '--release', '21', '-d', str(OUT), str(SOURCE / 'DbPreflight.java')], check=True)
subprocess.run([str(jdk / 'java.exe'), '-cp', str(OUT), 'DbPreflight', '--self-test'], check=True)
files = [OUT / name for name in ('DbPreflight.java', 'DbPreflight.class', 'configmap.yaml', 'db-login-job.yaml', 'configure-production.sh', 'README.txt')]
lines = [hashlib.sha256(path.read_bytes()).hexdigest() + '  ' + path.name for path in files]
(OUT / 'SHA256SUMS').write_text('\n'.join(lines) + '\n', encoding='ascii', newline='\n')
assert b'\r' not in (OUT / 'SHA256SUMS').read_bytes()
archive = ROOT / '.deploy/portal-bootstrap-20261026.zip'
with zipfile.ZipFile(archive, 'w', compression=zipfile.ZIP_DEFLATED) as target:
    for path in files + [OUT / 'SHA256SUMS']:
        target.write(path, OUT.name + '/' + path.name)
with zipfile.ZipFile(archive) as target:
    assert target.testzip() is None
print('CREDENTIAL_FREE_BOOTSTRAP_PACKAGE=' + str(archive))
print('BYTES=' + str(archive.stat().st_size))
print('SHA256=' + hashlib.sha256(archive.read_bytes()).hexdigest())
