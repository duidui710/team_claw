"""Catch stale gateway bridge assets whether copied verbatim or bundled."""
import json
import hashlib
import tempfile
import unittest
from io import BytesIO
from pathlib import Path

from zipfile import ZipFile

from collector_runtime_files import COLLECTOR_RUNTIME_FILES
from prepare_group_delivery import (BACKEND_JAR, COLLECTOR_CONTEXT, EVIDENCE, FRONTEND_DIST, IMAGE_FILES, WASM_INDEX,
                                    prepare, scan_market_dist, verify)
from render_group_deployment import PLUGIN_KEYS


APPLICATION_CLASS = 'BOOT-INF/classes/com/ciic/platform/PlatformApplication.class'


def backend_jar(**classes):
    data = BytesIO()
    with ZipFile(data, 'w') as jar:
        jar.writestr(APPLICATION_CLASS, b'\xca\xfe\xba\xbe fixture')
        for name, constants in classes.items():
            jar.writestr('BOOT-INF/classes/com/ciic/platform/' + name + '.class', b'\xca\xfe\xba\xbe' + constants)
    return data.getvalue()


class MarketAssetBoundaryTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / 'assets').mkdir()
        (self.root / 'index.html').write_text('<script src="/assets/index.js"></script>')
        (self.root / 'assets/index.js').write_text('fetch("/api/v1/me")')

    def test_market_assets_with_fixed_market_api_pass(self):
        self.assertEqual(set(scan_market_dist(self.root)), {'index.html', 'assets/index.js'})

    def test_rejects_old_public_injection_file_even_when_empty(self):
        (self.root / 'higress-configuration-dialog.js').touch()
        with self.assertRaisesRegex(ValueError, 'Legacy gateway bridge asset'):
            scan_market_dist(self.root)

    def test_rejects_legacy_reference_in_a_hashed_bundle(self):
        (self.root / 'assets/index.js').write_text('fetch("/platform-ui/api/v1/me")')
        with self.assertRaisesRegex(ValueError, 'Legacy gateway bridge reference'):
            scan_market_dist(self.root)

    def test_rejects_legacy_embed_view_in_nested_folder(self):
        (self.root / 'assets/InlineGovernance-a1b2c3.js').touch()
        with self.assertRaisesRegex(ValueError, 'Legacy gateway bridge asset'):
            scan_market_dist(self.root)

    def test_rejects_symlinks(self):
        (self.root / 'old.js').symlink_to('assets/index.js')
        with self.assertRaisesRegex(ValueError, 'symbolic link'):
            scan_market_dist(self.root)


class GroupArchiveTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.staging = self.root / 'stage'
        self.archive = self.root / 'delivery.zip'
        self.evidence = self.root / 'evidence.json'
        self.dist = self.staging / FRONTEND_DIST
        for component, names in IMAGE_FILES.items():
            for name in names:
                self.put(f'images/{component}/{name}', b'synthetic context fixture')
        backend = backend_jar(NativeConsoleClient=b'/v1/domains', ConsolePublishedRoutes=b'marketPublication')
        self.put(BACKEND_JAR, backend)
        self.put(FRONTEND_DIST + 'index.html', b'<script src="/assets/index.js"></script>')
        self.put(FRONTEND_DIST + 'assets/index.js', b'fetch("/api/v1/me")')
        self.put(FRONTEND_DIST + 'assets/nested/illustration.avif', b'illustration')
        self.put(FRONTEND_DIST + 'licenses/example.txt', b'font license fixture')
        wasm = b'\x00asm\x01\x00\x00\x00'
        digest = hashlib.sha256(wasm).hexdigest()
        path = 'owned/' + digest + '.wasm'
        self.put('gateway/wasm/' + path, wasm)
        self.put(WASM_INDEX, json.dumps({key: {'path': path, 'sha256': digest} for key in PLUGIN_KEYS}).encode())
        self.report = {'localDeploymentVerificationPassed': True, 'originalGatewayAndServicesPreserved': True,
                       'groupConnectivityVerified': False, 'localImages': dict.fromkeys(IMAGE_FILES, 'fixture'),
                       'backendJarSHA256': hashlib.sha256(backend).hexdigest(),
                       'marketAssetSHA256': scan_market_dist(self.dist),
                       'collectorSourceSHA256': {name: hashlib.sha256((self.staging / COLLECTOR_CONTEXT / name).read_bytes()).hexdigest()
                                                 for name in COLLECTOR_RUNTIME_FILES}}
        self.evidence.write_text(json.dumps(self.report))

    def put(self, name, data):
        path = self.staging / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)

    def test_complete_static_manifest_includes_nested_assets_and_license(self):
        count = prepare(self.staging, self.evidence, self.archive)
        self.assertEqual(verify(self.archive), count)
        with ZipFile(self.archive) as bundle:
            hashes = json.loads(bundle.read('manifest.json'))['sha256']
            self.assertEqual({name.removeprefix(FRONTEND_DIST): value for name, value in hashes.items()
                              if name.startswith(FRONTEND_DIST)}, self.report['marketAssetSHA256'])

    def test_archive_verifier_rejects_pruned_license_even_with_rewritten_manifest(self):
        prepare(self.staging, self.evidence, self.archive)
        replacement = self.root / 'incomplete.zip'
        omitted = FRONTEND_DIST + 'licenses/example.txt'
        with ZipFile(self.archive) as source, ZipFile(replacement, 'w') as target:
            manifest = json.loads(source.read('manifest.json'))
            del manifest['sha256'][omitted]
            for name in source.namelist():
                if name not in ('manifest.json', omitted):
                    target.writestr(name, source.read(name))
            target.writestr('manifest.json', json.dumps(manifest))
        with self.assertRaisesRegex(ValueError, 'different build'):
            verify(replacement)

    def test_pack_rejects_legacy_backend_even_with_matching_evidence(self):
        for legacy in ('NativeConsoleBridgeController', 'RetiredNativeConsoleEditGuard$Rule'):
            with self.subTest(legacy=legacy):
                backend = backend_jar(**{legacy: b'stale controller'})
                self.put(BACKEND_JAR, backend)
                self.report['backendJarSHA256'] = hashlib.sha256(backend).hexdigest()
                self.evidence.write_text(json.dumps(self.report))
                with self.assertRaisesRegex(ValueError, 'Legacy gateway bridge in backend'):
                    prepare(self.staging, self.evidence, self.archive)
                self.assertFalse(self.archive.exists())

    def test_verify_rejects_legacy_backend_even_with_rewritten_manifest_and_evidence(self):
        prepare(self.staging, self.evidence, self.archive)
        for marker in (b'guardNativeEdit', b'/internal/v1/native-console'):
            with self.subTest(marker=marker):
                backend = backend_jar(ConsolePublishedRoutes=marker)
                checksum = hashlib.sha256(backend).hexdigest()
                replacement = self.root / 'legacy-backend.zip'
                report = {**self.report, 'backendJarSHA256': checksum}
                data = json.dumps(report).encode()
                with ZipFile(self.archive) as source, ZipFile(replacement, 'w') as target:
                    manifest = json.loads(source.read('manifest.json'))
                    manifest['backendJarSHA256'] = manifest['sha256'][BACKEND_JAR] = checksum
                    manifest['sha256'][EVIDENCE] = hashlib.sha256(data).hexdigest()
                    for name in source.namelist():
                        if name not in ('manifest.json', BACKEND_JAR, EVIDENCE):
                            target.writestr(name, source.read(name))
                    target.writestr(BACKEND_JAR, backend)
                    target.writestr(EVIDENCE, data)
                    target.writestr('manifest.json', json.dumps(manifest))
                with self.assertRaisesRegex(ValueError, 'Legacy gateway bridge in backend'):
                    verify(replacement)

    def test_pack_rejects_non_spring_boot_backend_even_with_matching_evidence(self):
        backend = b'not a backend jar'
        self.put(BACKEND_JAR, backend)
        self.report['backendJarSHA256'] = hashlib.sha256(backend).hexdigest()
        self.evidence.write_text(json.dumps(self.report))
        with self.assertRaisesRegex(ValueError, 'Invalid Spring Boot backend JAR'):
            prepare(self.staging, self.evidence, self.archive)
        self.assertFalse(self.archive.exists())

    def test_pack_rejects_unverified_market_build(self):
        self.put(FRONTEND_DIST + 'assets/index.js', b'changed build')
        with self.assertRaisesRegex(ValueError, 'different build'):
            prepare(self.staging, self.evidence, self.archive)
        self.assertFalse(self.archive.exists())

    def test_pack_rejects_new_top_level_files_instead_of_silently_dropping_them(self):
        self.put(FRONTEND_DIST + 'unknown.txt', b'unexpected')
        with self.assertRaisesRegex(ValueError, 'Unexpected or missing market delivery files'):
            prepare(self.staging, self.evidence, self.archive)
        self.assertFalse(self.archive.exists())

    def test_pack_rejects_old_evidence_without_collector_runtime_identity(self):
        del self.report['collectorSourceSHA256']
        self.evidence.write_text(json.dumps(self.report))
        with self.assertRaisesRegex(ValueError, 'Collector runtime evidence'):
            prepare(self.staging, self.evidence, self.archive)
        self.assertFalse(self.archive.exists())

    def test_archive_rejects_changed_collector_runtime_with_rewritten_manifest(self):
        prepare(self.staging, self.evidence, self.archive)
        replacement = self.root / 'collector-modified.zip'
        changed = COLLECTOR_CONTEXT + 'collector/contract_usage.py'
        data = b'different collector build'
        with ZipFile(self.archive) as source, ZipFile(replacement, 'w') as target:
            manifest = json.loads(source.read('manifest.json'))
            manifest['sha256'][changed] = hashlib.sha256(data).hexdigest()
            for name in source.namelist():
                if name not in ('manifest.json', changed):
                    target.writestr(name, source.read(name))
            target.writestr(changed, data)
            target.writestr('manifest.json', json.dumps(manifest))
        with self.assertRaisesRegex(ValueError, 'Collector runtime evidence'):
            verify(replacement)
