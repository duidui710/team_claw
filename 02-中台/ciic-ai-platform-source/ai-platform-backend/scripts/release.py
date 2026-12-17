#!/usr/bin/env python3
"""Verify sealed plugin binaries or prepare clean Kubernetes image build contexts."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil

from collector_runtime_files import COLLECTOR_RUNTIME_FILES
from prepare_group_delivery import check_backend_boundary, check_delivery_market_files, scan_market_dist
from render_group_deployment import plugin_urls

BACKEND = Path(__file__).resolve().parents[1]
ROOT = BACKEND.parent
LOCK = ROOT / 'deploy' / 'wasm-index.json'
FRONTEND = ROOT / 'ai-platform-frontend'
WEB_FILES = ('Dockerfile', 'entrypoint.sh', 'nginx-main.conf', 'nginx.conf.template')
WASM_HEADER = b'\0asm\1\0\0\0'


def sha256(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def check_wasm(directory, index):
    plugin_urls(index, 'https://artifacts.example.test')  # Validate paths and pins before reading.
    entries = {}
    for key, item in sorted(index.items()):
        relative = item['path']
        if relative in entries:
            if item['sha256'] != entries[relative]:
                raise ValueError('Conflicting checksums for ' + relative)
            continue
        path = directory / relative
        if not path.is_file() or path.is_symlink() or not path.resolve().is_relative_to(directory.resolve()):
            raise ValueError('Missing or unsafe WASM file for ' + key)
        with path.open('rb') as data:
            header = data.read(len(WASM_HEADER))
        if path.stat().st_size <= len(WASM_HEADER) or header != WASM_HEADER or sha256(path) != item['sha256']:
            raise ValueError('Invalid WASM header or checksum for ' + key)
        entries[relative] = item['sha256']
    return entries


def contexts(destination, jar, dist):
    check_backend_boundary(jar)
    market_hashes = scan_market_dist(dist)
    check_delivery_market_files(market_hashes)
    staging = {'backend/Dockerfile': BACKEND / 'deploy/Dockerfile', 'backend/backend.jar': jar,
               'collector/Dockerfile': BACKEND / 'deploy/collector.Dockerfile'}
    staging.update(('collector/' + name, BACKEND / name) for name in COLLECTOR_RUNTIME_FILES)
    staging.update(('frontend/deploy/' + name, FRONTEND / 'deploy' / name) for name in WEB_FILES)
    staging.update(('frontend/dist/' + name, dist / name) for name in market_hashes)
    if not all(path.is_file() and not path.is_symlink() for path in staging.values()):
        raise ValueError('Build context inputs must be ordinary files')
    destination.mkdir(parents=True, exist_ok=False)
    for name, origin in staging.items():
        output = destination / name
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(origin, output)
    manifest = {name: sha256(destination / name) for name in sorted(staging)}
    (destination / 'checksums.json').write_text(json.dumps(manifest, indent=2) + '\n')
    return len(manifest)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    cmd = parser.add_subparsers(dest='command', required=True)
    verify = cmd.add_parser('check-wasm')
    verify.add_argument('directory', type=Path)
    verify.add_argument('--index', type=Path, default=LOCK)
    package = cmd.add_parser('contexts')
    package.add_argument('output', type=Path)
    package.add_argument('--jar', type=Path, default=BACKEND / 'target/ai-platform-backend-0.1.0-SNAPSHOT.jar')
    package.add_argument('--dist', type=Path, default=FRONTEND / 'dist')
    args = parser.parse_args()
    try:
        if args.command == 'check-wasm':
            indexes = json.loads(args.index.read_text())
            print(f'{len(check_wasm(args.directory, indexes))} WASM files verified against the lock file.')
        else:
            print(f'{contexts(args.output, args.jar, args.dist)} context files copied and hashed; no images built or deployed.')
    except (OSError, TypeError, ValueError) as exc:
        raise SystemExit('Release input rejected: ' + str(exc)) from None


if __name__ == '__main__':
    main()
