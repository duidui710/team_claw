#!/usr/bin/env python3
"""Mirror the official multi-platform Higress images without changing digests."""
import argparse
import hashlib
import json
import subprocess
from pathlib import Path

from delivery import lock, registry


def verify(ref, row):
    raw = subprocess.check_output(['skopeo', 'inspect', '--raw', ref])
    if 'sha256:' + hashlib.sha256(raw).hexdigest() != row['digest']:
        raise ValueError(f'Image index digest mismatch: {ref}')
    manifests = json.loads(raw)['manifests']
    actual = {f"{m['platform']['os']}/{m['platform']['architecture']}": m['digest']
              for m in manifests if m.get('platform', {}).get('os') == 'linux'}
    if actual != row['platforms']:
        raise ValueError(f'Image platforms mismatch: {ref}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('verify-upstream')
    commands.add_parser('export')
    for cmd in ('mirror', 'import', 'verify-private'):
        commands.add_parser(cmd).add_argument('registry', metavar='HOST[/PROJECT]')
    for cmd in ('export', 'import'):
        commands.choices[cmd].add_argument('directory', type=Path)
    args = parser.parse_args()
    images = lock('images')
    if hasattr(args, 'registry'):
        prefix = registry(args.registry)
    if hasattr(args, 'directory'):
        directory = args.directory.resolve()
        if ':' in str(directory):
            raise ValueError('OCI transfer directory cannot contain a colon')
        if args.command == 'export':
            directory.mkdir(parents=True, exist_ok=True)
        elif not directory.is_dir():
            raise ValueError(f'OCI transfer directory does not exist: {directory}')
    for row in images['images']:
        name, digest = row['name'], row['digest']
        upstream = f"docker://{row['source']}@{digest}"
        if hasattr(args, 'registry'):
            private = f'docker://{prefix}/higress/{name}:{images["version"]}'
        if hasattr(args, 'directory'):
            local = f'oci:{directory / name}:{images["version"]}'
        if args.command.startswith('verify'):
            verify(upstream if args.command == 'verify-upstream' else private, row)
        else:
            if args.command == 'export':
                source, destination = upstream, local
            elif args.command == 'import':
                source, destination = local, private
            else:
                source, destination = upstream, private
            verify(source, row)
            subprocess.run(['skopeo', 'copy', '--all', '--preserve-digests', source, destination], check=True)
            verify(destination, row)
        print(f'{name}: {digest} OK', flush=True)


if __name__ == '__main__':
    main()
