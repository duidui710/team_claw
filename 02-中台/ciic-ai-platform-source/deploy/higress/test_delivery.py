"""Offline delivery regression tests; installation still needs a target-cluster smoke test."""
import json
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from delivery import HERE, check_bundle, lock, registry
from render import capture_overlay


class DeliveryTest(unittest.TestCase):
    def test_complete_locked_chart(self):
        chart = lock('chart')
        self.assertEqual(chart['version'], lock('images')['version'])
        self.assertEqual(check_bundle(chart['chart']).name, f"higress-{chart['version']}.tgz")

    def test_registry_does_not_accept_urls_or_credentials(self):
        self.assertEqual(registry('registry.example:5443/group'), 'registry.example:5443/group')
        for invalid in ('https://registry.example', 'user@registry.example', 'registry.example/', 'a/b:c'):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                registry(invalid)

    def test_rendered_group_install(self):
        ns, prefix, pull = 'release-verify', 'registry.example:5443/group', 'registry-pull'
        with tempfile.TemporaryDirectory(prefix='higress-delivery-test-') as tmp:
            root = Path(tmp)
            capture = root / 'intent.json'
            capture.write_text(json.dumps({
                'gatewayNamespace': ns, 'bridgeName': 'default',
                'gatewayWorkloadLabels': {'app': 'higress-gateway', 'higress': f'{ns}-higress-gateway'},
                'mergeRegistries': [{'name': name, 'type': 'dns',
                    'domain': 'capture.ai-platform.svc.cluster.local', 'port': 18872}
                    for name in ('platform-capture-agent.internal', 'platform-trial-collector')],
                'gatewayPodVolume': {'name': 'ai-platform-capture-tls', 'secret': {'secretName': 'gw-capture', 'defaultMode': 0o440}},
                'gatewayContainerVolumeMount': {'name': 'ai-platform-capture-tls',
                    'mountPath': '/etc/capture', 'readOnly': True},
                'gatewayContainerEnvironment': [{'name': 'PLATFORM_CAPTURE_KEY',
                    'valueFrom': {'secretKeyRef': {'name': 'gw-capture', 'key': 'capture-token'}}}],
            }))
            with self.assertRaises(ValueError):
                capture_overlay(capture, 'wrong-namespace')
            out = root / 'output'
            args = [sys.executable, '-B', str(HERE / 'render.py'), '--registry', prefix,
                    '--namespace', ns, '--pull-secret', pull, '--managed-by', 'release-owner', '--kube-version', '1.32.0', str(out)]
            subprocess.run([*args[:-1], '--capture-intent', str(capture), args[-1]], check=True, capture_output=True)
            rendered = (out / '03-higress.yaml').read_text()
            crds = (out / '01-crds.yaml').read_text()
            seed = json.loads((out / '02-create-only.json').read_text())
            self.assertEqual(rendered.count('\nkind: Deployment\n'), 4)
            self.assertEqual(rendered.count('\nkind: IngressClass\n'), 1)
            self.assertNotIn('\nkind: Ingress\n', rendered)
            self.assertNotIn('\nkind: Secret\n', rendered)
            self.assertNotIn('higress-registry.cn-hangzhou.cr.aliyuncs.com', rendered)
            self.assertEqual(rendered.count(f'- name: {pull}\n'), 4)
            self.assertEqual(set(re.findall(r'(?m)^\s*(?:- )?image: (\S+)$', rendered)),
                             {f'{prefix}/higress/{r["name"]}@{r["digest"]}' for r in lock('images')['images']})
            self.assertIn('route.default.initialized: "true"', rendered)
            self.assertIn('http://higress-plugin-server.release-verify.svc/plugins/${name}/${version}/plugin.wasm', rendered)
            self.assertIn('- name: PLATFORM_CAPTURE_KEY\n', rendered)
            self.assertIn('key: capture-token\n', rendered)
            self.assertIn('mountPath: /etc/capture\n', rendered)
            self.assertEqual(rendered.count('fsGroup: 1337'), 1)
            self.assertIn('defaultMode: 288', rendered)
            self.assertIn('runAsGroup: 1337', rendered)
            self.assertIn('net.ipv4.ip_unprivileged_port_start', rendered)
            self.assertEqual(crds.count('\nkind: CustomResourceDefinition\n'), 4)
            self.assertEqual([item['kind'] for item in seed['items']], ['Secret', 'McpBridge', 'WasmPlugin'])
            self.assertEqual(len(seed['items'][1]['spec']['registries']), 2)
            self.assertEqual(seed['items'][1]['metadata']['labels'],
                             {'platform.ciic.com/managed-by': 'release-owner'})
            self.assertEqual(seed['items'][2]['spec']['failStrategy'], 'FAIL_CLOSE')
            self.assertEqual(seed['items'][2]['spec']['defaultConfig']['consumers'], [])
            self.assertFalse(seed['items'][2]['spec']['defaultConfig']['global_auth'])
            bare = root / 'bare'
            subprocess.run([*args[:-1], str(bare)], check=True, capture_output=True)
            self.assertNotIn('PLATFORM_CAPTURE_KEY', (bare / '03-higress.yaml').read_text())
            self.assertNotIn('fsGroup: 1337', (bare / '03-higress.yaml').read_text())
            basic_seed = json.loads((bare / '02-create-only.json').read_text())
            self.assertEqual(basic_seed['items'][1]['spec']['registries'], [])


if __name__ == '__main__':
    unittest.main()
