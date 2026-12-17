"""Exercise offline bundle assembly without building or downloading images."""
import hashlib
import importlib.util
import json
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('package_offline', Path(__file__).with_name('package-offline.py'))
pack = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pack)


class PackageTest(unittest.TestCase):
    def test_assembly_and_checksum(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'artifacts').mkdir()
            wasm = root / 'input.tar.gz'
            wasm.write_bytes(b'sealed wasm fixture')
            (root / 'artifacts' / f'{pack.WASM_NAME}.sha256').write_text(f'{pack.sha256(wasm)}  {pack.WASM_NAME}\n')
            sample = root / 'README.md'
            sample.write_text('tracked checkout\n')
            commit = '1234567'

            def run(*args, **kwargs):
                if args[:2] == ('git', 'archive'):
                    self.assertEqual(args[-1], commit)
                    with tarfile.open(fileobj=kwargs['stdout'], mode='w') as tar:
                        tar.add(sample, arcname='README.md')
                elif args[0] == 'bash':
                    work = Path(args[-1]); work.mkdir()
                    for name in ('platform-images.tar', 'platform-images.tar.sha256', 'images.json', 'private-build-log'):
                        (work / name).touch()
                else:
                    self.assertEqual(args[2:4], ('deploy/higress/mirror_images.py', 'export'))
                    oci = Path(args[-1]); oci.mkdir()
                    (oci / 'index.json').touch()

            with (patch.object(pack, 'ROOT', root), patch.object(pack, 'git', side_effect=('', commit)),
                  patch.object(pack, 'run', side_effect=run), patch.object(pack.shutil, 'which', return_value='/bin/skopeo')):
                result = pack.assemble('linux/amd64', 'test-v1', wasm, root / 'dist')
            self.assertEqual(result.with_suffix('.tar.sha256').read_text().split(),
                             [hashlib.sha256(result.read_bytes()).hexdigest(), result.name])
            with tarfile.open(result) as tar:
                prefix = result.stem + '/'
                self.assertEqual({entry.name.removeprefix(prefix) for entry in tar if entry.isfile()}, {
                    'platform/platform-images.tar', 'platform/platform-images.tar.sha256', 'platform/images.json',
                    'higress-oci/index.json', 'deployment/README.md', 'release.json',
                    f'wasm/{pack.WASM_NAME}', f'wasm/{pack.WASM_NAME}.sha256',
                })
                self.assertEqual(json.load(tar.extractfile(prefix + 'release.json'))['commit'], commit)

    def test_wrong_wasm_and_dirty_checkout_stop_before_build(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'artifacts').mkdir()
            wasm = root / 'bad.tar.gz'
            wasm.write_bytes(b'bad')
            output = root / 'output'
            (root / 'artifacts' / f'{pack.WASM_NAME}.sha256').write_text(f'{"0" * 64}  {pack.WASM_NAME}\n')
            with patch.object(pack, 'git', return_value=' M README.md'), patch.object(pack, 'run') as run:
                with self.assertRaisesRegex(ValueError, 'clean Git checkout'):
                    pack.assemble('linux/amd64', 'test-v1', wasm, output)
                run.assert_not_called()
            with (patch.object(pack, 'ROOT', root), patch.object(pack, 'git', return_value=''),
                  patch.object(pack, 'run') as run):
                with self.assertRaisesRegex(ValueError, 'SHA-256'):
                    pack.assemble('linux/amd64', 'test-v1', wasm, output)
                run.assert_not_called()
            self.assertFalse(output.exists())


if __name__ == '__main__':
    unittest.main()
