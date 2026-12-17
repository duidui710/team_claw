#!/usr/bin/env python3
"""Build and package the complete offline handoff without using a target cluster."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile

ROOT = Path(__file__).resolve().parent.parent
WASM_NAME = 'ai-platform-wasm-2026-12-15.tar.gz'
IMAGE_PREFIX = 'ai-platform-transfer'
PLATFORMS = ('linux/amd64', 'linux/arm64')


def sha256(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def verify_wasm(source):
    digest, name = (ROOT / 'artifacts' / f'{WASM_NAME}.sha256').read_text().split()
    if name != WASM_NAME or sha256(source) != digest:
        raise ValueError(f'Expected the sealed {WASM_NAME} (SHA-256 does not match)')


def run(*args, **kwargs):
    return subprocess.run(args, cwd=ROOT, check=True, **kwargs)


def git(*args):
    return run('git', *args, stdout=subprocess.PIPE, text=True).stdout.strip()


def assemble(platform, tag, wasm, output):
    if not re.fullmatch(r'[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}', tag) or tag == 'latest':
        raise ValueError('Use a versioned image tag; latest is not allowed')
    if output.exists() or output.is_symlink():
        raise ValueError('Use a new output directory')
    if git('status', '--porcelain', '--untracked-files=all'):
        raise ValueError('Start with a clean Git checkout so the images and archived checkout match')
    commit = git('rev-parse', 'HEAD')
    verify_wasm(wasm)
    if not shutil.which('skopeo'):
        raise ValueError('Install Skopeo before building the package')

    output.mkdir(parents=True, exist_ok=False)
    name = f'ai-platform-offline-{tag}-{platform.split("/")[1]}'
    with tempfile.TemporaryDirectory(dir=output, prefix='.package-') as tmp:
        work = Path(tmp)
        bundle = work / name
        for directory in ('deployment', 'platform', 'wasm'):
            (bundle / directory).mkdir(parents=True)
        # Include the committed checkout, never working-machine output, settings or auth files.
        checkout = work / 'checkout.tar'
        with checkout.open('wb') as out:
            run('git', 'archive', '--format=tar', commit, stdout=out)
        with tarfile.open(checkout) as archive:
            archive.extractall(bundle / 'deployment', filter='data')
        shutil.copyfile(wasm, bundle / 'wasm' / WASM_NAME)
        verify_wasm(bundle / 'wasm' / WASM_NAME)
        shutil.copyfile(ROOT / 'artifacts' / f'{WASM_NAME}.sha256', bundle / 'wasm' / f'{WASM_NAME}.sha256')

        platform_build = work / 'platform-build'
        run('bash', 'deploy/build-images.sh', 'archive', platform, IMAGE_PREFIX, tag, str(platform_build))
        for file in ('platform-images.tar', 'platform-images.tar.sha256', 'images.json'):
            (platform_build / file).rename(bundle / 'platform' / file)
        run(sys.executable, '-B', 'deploy/higress/mirror_images.py', 'export', str(bundle / 'higress-oci'))
        (bundle / 'release.json').write_text(json.dumps({
            'commit': commit, 'platform': platform, 'tag': tag, 'platformImagePrefix': IMAGE_PREFIX,
        }, indent=2) + '\n', encoding='utf-8')
        archive_path = work / f'{name}.tar'
        with tarfile.open(archive_path, 'w') as archive:
            archive.add(bundle, arcname=name)
        check_path = work / f'{archive_path.name}.sha256'
        check_path.write_text(f'{sha256(archive_path)}  {archive_path.name}\n', encoding='utf-8')
        check_path.rename(output / check_path.name)
        archive_path.rename(output / archive_path.name)
    return output / archive_path.name


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('platform', choices=PLATFORMS)
    parser.add_argument('tag', help='versioned tag for the three platform images')
    parser.add_argument('wasm_archive', type=Path, help='sealed WASM archive supplied separately from Git')
    parser.add_argument('new_output_directory', type=Path, help='new directory, preferably under build/')
    args = parser.parse_args()
    try:
        print(assemble(args.platform, args.tag, args.wasm_archive.resolve(), args.new_output_directory.absolute()))
    except (OSError, ValueError, subprocess.CalledProcessError, tarfile.TarError) as exc:
        parser.exit(1, f'{exc}\n')


if __name__ == '__main__':
    main()
