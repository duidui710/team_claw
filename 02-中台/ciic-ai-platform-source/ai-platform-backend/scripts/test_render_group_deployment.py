"""Validate packaged capture credentials are connected without rendering key values."""
import json
import unittest
from pathlib import Path

from render_group_deployment import render

ROOT = Path(__file__).resolve().parents[2]


class GroupCaptureCredentialsTest(unittest.TestCase):
    def test_trial_signer_gateway_and_collector_reference_capture_secrets(self):
        settings_file = ROOT / 'ai-platform-backend/deploy/kubernetes/group.settings.example.json'
        settings = json.loads(settings_file.read_text().replace('.invalid', '.test')
                              .replace('REPLACE_WITH_BUILT_IMAGE_DIGEST', '1' * 64)
                              .replace('REPLACE_WITH_GROUP_PERSISTENT_STORAGE_CLASS', 'standard'))
        settings['collector']['secretName'] = 'fixture-collector-secret'
        settings['gatewayCaptureSecret'] = 'fixture-gateway-secret'
        documents = render(settings, json.loads((ROOT / 'deploy/wasm-index.json').read_text()))

        workloads = {d['metadata']['name']: d['spec']['template']['spec']
                     for d in documents['platform.json']['items'] if d['kind'] == 'Deployment'}
        backend = workloads['ai-platform-backend']['containers'][0]['env']
        signer = [e for e in backend if e['name'] == 'PLATFORM_TRIAL_CAPTURE_KEY']
        self.assertEqual(signer, [{'name': 'PLATFORM_TRIAL_CAPTURE_KEY', 'valueFrom': {'secretKeyRef': {
            'name': 'fixture-collector-secret', 'key': 'capture-token'}}}])
        collector = workloads['ai-platform-collector']
        self.assertTrue(any(v.get('secret', {}).get('secretName') == 'fixture-collector-secret'
                            for v in collector['volumes']))
        self.assertEqual(documents['gateway-merge-intent.json']['gatewayContainerEnvironment'], [{
            'name': 'PLATFORM_CAPTURE_KEY', 'valueFrom': {'secretKeyRef': {
                'name': 'fixture-gateway-secret', 'key': 'capture-token'}}}])
        self.assertFalse(any('PLATFORM_TRIAL_CAPTURE_KEY' in row.get('data', {})
                             for row in documents['platform.json']['items'] if row['kind'] == 'ConfigMap'))


if __name__ == '__main__':
    unittest.main()
