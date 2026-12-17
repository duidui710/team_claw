#!/usr/bin/env python3
"""Pack and verify the three locally tested deployment contexts for group delivery."""
import argparse
import hashlib
from io import BytesIO
import json
import os
from pathlib import Path, PurePosixPath
from tempfile import NamedTemporaryFile
from zipfile import BadZipFile, ZIP_DEFLATED, ZipFile

from collector_runtime_files import COLLECTOR_RUNTIME_FILES
from render_group_deployment import plugin_urls


ROOT = Path(__file__).resolve().parents[1]
IMAGE_FILES = {
    'backend': ('Dockerfile', 'backend.jar'),
    'collector': ('Dockerfile', *COLLECTOR_RUNTIME_FILES, 'collector/content_events.py',
                  'collector/encrypted_frames.py', 'collector/higress_access.py', 'collector/run_fixture.py'),
    'frontend': ('deploy/Dockerfile', 'deploy/entrypoint.sh', 'deploy/nginx-main.conf',
                 'deploy/nginx.conf.template'),
}
RENDERERS = ('render_group_deployment.py', 'render_deployment.py', 'render_collector_deployment.py',
             'render_four_views_observers.py')
SETTINGS = 'deploy/kubernetes/group.settings.example.json'
WASM_INDEX = 'gateway/wasm-index.json'
EVIDENCE = 'evidence/local-release-verification.json'
BACKEND_JAR = 'images/backend/backend.jar'
COLLECTOR_CONTEXT = 'images/collector/'
FRONTEND_DIST = 'images/frontend/dist/'
BRIDGE_MARKERS = (
    b'platform-ui/', b'platform-api-root', b'higress-configuration-dialog',
    b'inline-governance', b'platform-governance-submit', b'platform-governance-saved',
    b'/internal/v1/native-console', b'openhigressconfiguration',
)


BACKEND_APPLICATION = 'BOOT-INF/classes/com/ciic/platform/PlatformApplication.class'
BACKEND_BRIDGE_CLASSES = {'NativeConsoleBridgeController', 'RetiredNativeConsoleEditGuard'}
BACKEND_BRIDGE_MARKERS = (b'/internal/v1/native-console', b'guardNativeEdit')


def check_backend_boundary(artifact):
    """Recognize our Boot artifact and reject retired code even if evidence matches its digest."""
    try:
        with ZipFile(artifact) as backend:
            classes = [entry for entry in backend.infolist()
                       if entry.filename.startswith('BOOT-INF/classes/') and entry.filename.endswith('.class')]
            names = {entry.filename for entry in classes}
            if BACKEND_APPLICATION not in names or len(names) != len(classes):
                raise ValueError('Invalid Spring Boot backend JAR')
            for entry in classes:
                name = entry.filename
                stem = PurePosixPath(name).stem.partition('$')[0]
                code = backend.read(entry)
                if not code.startswith(b'\xca\xfe\xba\xbe'):
                    raise ValueError('Invalid Spring Boot backend JAR: ' + name)
                if stem in BACKEND_BRIDGE_CLASSES or any(marker in code for marker in BACKEND_BRIDGE_MARKERS):
                    raise ValueError('Legacy gateway bridge in backend: ' + name)
    except BadZipFile as exc:
        raise ValueError('Invalid Spring Boot backend JAR') from exc


def check_market_asset(name, data):
    path = PurePosixPath(name.lower())
    if (path.name in ('configuration.html', 'higress-configuration-dialog.js')
            or 'platform-ui' in path.parts or 'dist-console' in path.parts
            or path.name.startswith(('inlinegovernance-', 'consoleconfiguration-'))):
        raise ValueError('Legacy gateway bridge asset: ' + name)
    if path.suffix in ('.html', '.js', '.mjs', '.css', '.json', '.map', '.svg', '.txt'):
        if any(marker in data.lower() for marker in BRIDGE_MARKERS):
            raise ValueError('Legacy gateway bridge reference in market asset: ' + name)


def scan_market_dist(dist):
    if not (dist / 'index.html').is_file() or not any((dist / 'assets').glob('*.js')):
        raise ValueError('Incomplete market static build')
    hashes = {}
    for file in sorted(dist.rglob('*')):
        if file.is_symlink():
            raise ValueError('Market static build contains a symbolic link')
        if not file.is_file():
            continue
        name = file.relative_to(dist).as_posix()
        data = file.read_bytes()
        check_market_asset(name, data)
        hashes[name] = hashlib.sha256(data).hexdigest()
    return hashes


def check_delivery_market_files(hashes):
    if ('index.html' not in hashes or not any(name.startswith('assets/') and name.endswith('.js') for name in hashes)
            or not all(name == 'index.html' or name.startswith(('assets/', 'licenses/')) for name in hashes)):
        raise ValueError('Unexpected or missing market delivery files')


def digest(artifact):
    with artifact.open('rb') as data:
        return hashlib.file_digest(data, 'sha256').hexdigest()


def check_evidence(report, jar_digest, market_hashes, file_hashes):
    collector_hashes = {name: file_hashes[COLLECTOR_CONTEXT + name] for name in COLLECTOR_RUNTIME_FILES}
    if report.get('collectorSourceSHA256') != collector_hashes:
        raise ValueError('Collector runtime evidence is incomplete or for a different build')
    if (report['localDeploymentVerificationPassed'] is not True
            or report['backendJarSHA256'] != jar_digest
            or report.get('marketAssetSHA256') != market_hashes
            or report['originalGatewayAndServicesPreserved'] is not True
            or set(report['localImages']) != set(IMAGE_FILES)
            or report['groupConnectivityVerified'] is not False):
        raise ValueError('Local deployment evidence is incomplete or for a different build')


def verify(archive):
    with ZipFile(archive) as bundle:
        manifest = json.loads(bundle.read('manifest.json'))
        files = manifest['sha256']
        if sorted(bundle.namelist()) != sorted([*files, 'manifest.json']):
            raise ValueError('Archive contents differ from manifest')
        for name, expected in files.items():
            path = PurePosixPath(name)
            if path.is_absolute() or '..' in path.parts or '\\' in name:
                raise ValueError('Invalid archive path')
            with bundle.open(name) as data:
                if hashlib.file_digest(data, 'sha256').hexdigest() != expected:
                    raise ValueError('Archive checksum mismatch for ' + name)
        expected = {f'images/{component}/{name}' for component, names in IMAGE_FILES.items() for name in names}
        expected.update({WASM_INDEX, EVIDENCE, SETTINGS, 'README.md', *('scripts/' + s for s in RENDERERS)})
        index = json.loads(bundle.read(WASM_INDEX))
        plugin_urls(index, 'https://artifacts.test')
        for entry in index.values():
            name = 'gateway/wasm/' + entry['path']
            expected.add(name)
            with bundle.open(name) as data:
                if data.read(8) != b'\x00asm\x01\x00\x00\x00' or files[name] != entry['sha256']:
                    raise ValueError('Invalid WASM artifact ' + name)
        market_hashes = {name.removeprefix(FRONTEND_DIST): digest for name, digest in files.items()
                         if name.startswith(FRONTEND_DIST)}
        if set(files) != expected | {FRONTEND_DIST + name for name in market_hashes}:
            raise ValueError('Unexpected or missing delivery files')
        check_delivery_market_files(market_hashes)
        for name in market_hashes:
            check_market_asset(name, bundle.read(FRONTEND_DIST + name))
        check_backend_boundary(BytesIO(bundle.read(BACKEND_JAR)))
        check_evidence(json.loads(bundle.read(EVIDENCE)), files[BACKEND_JAR], market_hashes, files)
        if (manifest['productionReady'] is not False or manifest['groupConnectivityVerified'] is not False
                or manifest['backendJarSHA256'] != files[BACKEND_JAR]
                or manifest['pluginSettings'] != len(index)):
            raise ValueError('Invalid release scope')
        return len(files)


def prepare(staging, evidence, output):
    market_hashes = scan_market_dist(staging / FRONTEND_DIST)
    check_delivery_market_files(market_hashes)
    index = json.loads((staging / WASM_INDEX).read_text())
    plugin_urls(index, 'https://artifacts.test')
    files = {f'images/{component}/{name}': staging / 'images' / component / name
             for component, names in IMAGE_FILES.items() for name in names}
    files.update({FRONTEND_DIST + name: staging / FRONTEND_DIST / name for name in market_hashes})
    for entry in index.values():
        name = 'gateway/wasm/' + entry['path']
        files[name] = staging / name
    files.update({'scripts/' + name: ROOT / 'scripts' / name for name in RENDERERS})
    files.update({SETTINGS: ROOT / SETTINGS, WASM_INDEX: staging / WASM_INDEX,
                  EVIDENCE: evidence, 'README.md': ROOT.parent / 'docs' / '集团行业云部署手册.md'})
    hashes = {name: digest(path) for name, path in sorted(files.items())}
    if any(hashes[FRONTEND_DIST + name] != value for name, value in market_hashes.items()):
        raise ValueError('Market static build changed while preparing archive')
    check_evidence(json.loads(evidence.read_text()), hashes[BACKEND_JAR], market_hashes, hashes)
    manifest = {'format': 1, 'productionReady': False, 'groupConnectivityVerified': False,
                'backendJarSHA256': hashes[BACKEND_JAR], 'pluginSettings': len(index), 'sha256': hashes}
    checksum = output.with_suffix(output.suffix + '.sha256')
    if checksum.exists():
        raise FileExistsError(checksum)
    with NamedTemporaryFile(dir=output.parent) as temp, NamedTemporaryFile(dir=output.parent) as sum_temp:
        pending = Path(temp.name)
        with ZipFile(pending, 'w', ZIP_DEFLATED, compresslevel=5) as archive:
            for name, path in sorted(files.items()):
                archive.write(path, name)
            archive.writestr('manifest.json', json.dumps(manifest, indent=2) + '\n')
        count = verify(pending)
        Path(sum_temp.name).write_text(f'{digest(pending)}  {output.name}\n')
        pending.chmod(0o644)
        Path(sum_temp.name).chmod(0o644)
        os.link(pending, output)
        try:
            os.link(sum_temp.name, checksum)
        except OSError:
            output.unlink()
            raise
    return count


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    pack = commands.add_parser('pack')
    pack.add_argument('staging', type=Path)
    pack.add_argument('evidence', type=Path)
    pack.add_argument('archive', type=Path)
    scan = commands.add_parser('verify')
    scan.add_argument('archive', type=Path)
    market = commands.add_parser('scan-market')
    market.add_argument('dist', type=Path)
    args = parser.parse_args()
    if args.action == 'scan-market':
        print(json.dumps({'legacyBridgeAbsent': True, 'assetSHA256': scan_market_dist(args.dist)}, indent=2))
        return
    count = prepare(args.staging, args.evidence, args.archive) if args.action == 'pack' else verify(args.archive)
    print(f'Verified {count} file checksums and pinned plugin settings.')


if __name__ == '__main__':
    main()
