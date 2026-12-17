#!/usr/bin/env python3
"""Extract only kubeadm from rpm2cpio output of a signature-verified RPM."""
import hashlib
import sys
from pathlib import Path

data = sys.stdin.buffer.read()
offset = 0
target = Path(sys.argv[1])
while offset + 110 <= len(data):
    header = data[offset:offset + 110]
    if header[:6] not in (b'070701', b'070702'):
        raise RuntimeError('Invalid cpio header')
    size = int(header[54:62], 16)
    name_size = int(header[94:102], 16)
    name = data[offset + 110:offset + 110 + name_size - 1].decode()
    start = (offset + 110 + name_size + 3) & ~3
    end = start + size
    if end > len(data):
        raise RuntimeError('Truncated cpio payload')
    if name.lstrip('./') == 'usr/bin/kubeadm':
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data[start:end])
        target.chmod(0o755)
        print('RPM kubeadm SHA256:', hashlib.sha256(data[start:end]).hexdigest())
        break
    if name == 'TRAILER!!!':
        raise RuntimeError('kubeadm missing from RPM')
    offset = (end + 3) & ~3
else:
    raise RuntimeError('Incomplete cpio payload')
