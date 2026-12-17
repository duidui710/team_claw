#!/usr/bin/env python3
"""Check renderer boundaries with synthetic registry references. Does not contact a cluster."""
import hashlib
import json
from pathlib import Path

from render_group_deployment import MODEL_BALANCER_KEY, MODEL_BALANCER_PATH, MODEL_BALANCER_SHA, PLUGIN_KEYS, render

ROOT = Path(__file__).resolve().parents[1]
EXAMPLE = ROOT / 'deploy/kubernetes/group.settings.example.json'


def run():
    settings = json.loads(EXAMPLE.read_text().replace('.example.invalid', '.example.test')
                          .replace('REPLACE_WITH_BUILT_IMAGE_DIGEST', '1' * 64)
                          .replace('REPLACE_WITH_GROUP_PERSISTENT_STORAGE_CLASS', 'fixture-storage'))
    artifacts = {key: {'path': f'owned/{sha}.wasm', 'sha256': sha}
                 for key in PLUGIN_KEYS for sha in (hashlib.sha256(key.encode()).hexdigest(),)}
    artifacts[MODEL_BALANCER_KEY] = {'path': MODEL_BALANCER_PATH, 'sha256': MODEL_BALANCER_SHA}
    rendered = render(settings, artifacts)
    platform = rendered['platform.json']['items']
    deployments = {r['metadata']['name']: r for r in platform if r['kind'] == 'Deployment'}
    names = {'ai-platform-backend', 'ai-platform-collector', 'ai-platform-frontend'}
    assert deployments.keys() == names
    assert all(len(deployment['spec']['template']['spec']['containers']) == 1 for deployment in deployments.values())
    for manifest in rendered.values():
        payload = json.dumps(manifest).lower()
        assert not any(marker in payload for marker in ('native-console-bridge', 'platform-ui', '/internal/v1/native-console', 'bridge_token', 'bridge_public_origin'))
    role = next(x for x in platform if x['kind'] == 'Role' and x['metadata']['name'] == 'ai-platform-capability-manager')
    assert [r for r in role['rules'] if 'configmaps' in r['resources']] == [
        {'apiGroups': [''], 'resources': ['configmaps'], 'resourceNames': ['higress-config'], 'verbs': ['get', 'update']}]
    for resource in ('ingresses', 'wasmplugins'):
        assert [r['verbs'] for r in role['rules'] if r['resources'] == [resource]] == [
            ['get', 'list', 'create', 'update', 'delete']]
    assert all('secrets' not in r['resources'] and '*' not in r['resources'] for r in role['rules'])
    group = rendered['gateway-merge-intent.json']['groupEndpoints']
    assert group['console'] == {'origin': settings['consolePublicOrigin'], 'upstream': settings['consoleInternalOrigin'], 'access': 'SUPER_ADMIN_ONLY'}
    assert group['market']['origin'] != group['console']['origin']
    assert group['businessGateway']['origin'] != group['console']['origin']
    report = {'fixtureOnly': True, 'deployments': sorted(names), 'legacyConsoleProxyAbsent': True,
              'consoleDirectUpstreamDeclared': True, 'consoleSuperAdminPolicyDeclared': True,
              'marketMachineSystemConfigNamedAccessOnly': True, 'marketMachineGatewayInventoryAndWritesDeclared': True,
              'actualGroupAuthenticationTested': False, 'liveGroupDeploymentTested': False}
    capture = artifacts['PLATFORM_NATIVE_CAPTURE_PLUGIN_URL']
    observers = [r['spec'] for r in rendered['gateway-capture.json']['items'] if r['kind'] == 'WasmPlugin']
    assert len(observers) == 2 and all(o['sha256'] == capture['sha256'] for o in observers)
    assert all(o['url'] == settings['wasmOrigin'] + '/' + capture['path'] for o in observers)
    assert not any('envoyfilters' in r['resources'] for r in role['rules'])
    conf = next(r['data'] for r in platform if r['kind'] == 'ConfigMap')
    assert MODEL_BALANCER_KEY not in conf
    settings['gatewaySelector']['higress'] = 'fixture-gateway'
    settings['nativeModelDispatch'] = {'replicaAdminOrigins': ['http://127.0.0.1:19000', 'http://127.0.0.1:19001']}
    model = render(settings, artifacts)
    model_conf = next(r['data'] for r in model['platform.json']['items'] if r['kind'] == 'ConfigMap')
    assert model_conf[MODEL_BALANCER_KEY] == 'http://higress-plugin-server.ai-platform-gateway.svc/' + MODEL_BALANCER_PATH
    assert model['gateway-merge-intent.json']['nativeModelDispatch']['requiresPerPodPrivateAdminBridge'] is True
    for invalid in (['http://127.0.0.1:19000'], ['http://example.test:19000', 'http://127.0.0.1:19001'],
                    ['http://127.0.0.1:19000'] * 2, ['http://127.0.0.1:65536', 'http://127.0.0.1:19001']):
        settings['nativeModelDispatch']['replicaAdminOrigins'] = invalid
        try:
            render(settings, artifacts)
        except ValueError:
            continue
        raise AssertionError('Accepted invalid replica origins')
    report.update(formalCaptureArtifactSelected=True, modelDispatchOptInOnly=True)
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    run()
