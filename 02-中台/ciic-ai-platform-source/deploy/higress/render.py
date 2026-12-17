#!/usr/bin/env python3
"""Render unmodified Higress Chart plus the site's repeatable Kustomize overlay."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path

from delivery import HERE, check_bundle, dns_label, lock, registry, write_json


def resource(api, kind, name, namespace, **fields):
    return {'apiVersion': api, 'kind': kind,
            'metadata': {'name': name, 'namespace': namespace}, **fields}


def initial_resources(namespace, plugin_url, registries, managed_by):
    auth = resource('extensions.higress.io/v1alpha1', 'WasmPlugin', 'key-auth.internal', namespace, spec={
        'url': plugin_url.replace('${name}/${version}', 'key-auth/2.0.0'),
        'phase': 'AUTHN', 'priority': 310, 'defaultConfigDisable': False,
        'failStrategy': 'FAIL_CLOSE', 'imagePullPolicy': 'UNSPECIFIED_POLICY', 'matchRules': [],
        # This is the unused header name Higress Console uses by default, not a credential.
        'defaultConfig': {'global_auth': False, 'keys': ['x-higress-dummy-key'], 'allow': [], 'consumers': []},
    })
    auth['metadata']['labels'] = {'higress.io/internal': 'true', 'higress.io/resource-definer': 'higress',
        'higress.io/wasm-plugin-built-in': 'true', 'higress.io/wasm-plugin-category': 'auth',
        'higress.io/wasm-plugin-name': 'key-auth', 'higress.io/wasm-plugin-version': '2.0.0'}
    auth['metadata']['annotations'] = {'higress.io/wasm-plugin-title': 'Key Auth'}
    bridge = resource('networking.higress.io/v1', 'McpBridge', 'default', namespace,
                      spec={'proxies': [], 'registries': registries})
    # The release writer only updates an explicitly delegated bridge in its dedicated namespace.
    bridge['metadata']['labels'] = {'platform.ciic.com/managed-by': managed_by}
    secret = resource('v1', 'Secret', 'higress-console', namespace, type='Opaque')
    return {'apiVersion': 'v1', 'kind': 'List', 'items': [secret, bridge, auth]}


def capture_overlay(path, namespace):
    intent = json.loads(path.read_text(encoding='utf-8'))
    if (intent['gatewayNamespace'], intent['bridgeName']) != (namespace, 'default'):
        raise ValueError('Capture intent namespace/bridge does not match this Higress site')
    label = {'app': 'higress-gateway', 'higress': namespace + '-higress-gateway'}
    selector = intent['gatewayWorkloadLabels']
    if not selector or any(label.get(k) != v for k, v in selector.items()):
        raise ValueError(f'Capture intent selector does not match the gateway: {label}')
    env = intent['gatewayContainerEnvironment']
    volume = intent['gatewayPodVolume']
    mount = intent['gatewayContainerVolumeMount']
    if (volume['name'] != 'ai-platform-capture-tls' or mount['name'] != volume['name']
            or mount.get('readOnly') is not True or set(volume) != {'name', 'secret'}
            or len(env) != 1 or env[0].get('name') != 'PLATFORM_CAPTURE_KEY'
            or set(env[0]) != {'name', 'valueFrom'} or set(env[0]['valueFrom']) != {'secretKeyRef'}
            or env[0]['valueFrom']['secretKeyRef'] != {'name': volume['secret']['secretName'], 'key': 'capture-token'}):
        raise ValueError('Only the platform capture Secret mount and token reference are accepted')
    registries = intent['mergeRegistries']
    if ([r.get('name') for r in registries] != ['platform-capture-agent.internal', 'platform-trial-collector']
            or any(set(r) != {'name', 'type', 'domain', 'port'} or r['type'] != 'dns' or r['port'] != 18872
                   for r in registries)):
        raise ValueError('Expected only the two platform capture DNS registries on port 18872')
    patch = resource('apps/v1', 'Deployment', 'higress-gateway', namespace, spec={'template': {'spec': {
        # Stock gateway runs as UID/GID 1337; the capture Secret has group-readable 0440 files.
        # Keep the private key non-world-readable and let kubelet set the volume's group.
        'securityContext': {'fsGroup': 1337},
        'volumes': [volume], 'containers': [{'name': 'higress-gateway', 'volumeMounts': [mount], 'env': env}],
    }}})
    return patch, registries


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--registry', required=True, type=registry, help='mirrored image registry host[/project]')
    parser.add_argument('--namespace', default='ai-platform-gateway', type=dns_label)
    parser.add_argument('--ingress-class', default='ai-platform-higress', type=dns_label)
    parser.add_argument('--managed-by', default='ai-platform', type=dns_label,
                        help='platform owner label; match backend.managedBy (default: ai-platform)')
    parser.add_argument('--pull-secret', type=dns_label, help='existing image pull Secret in the gateway namespace')
    parser.add_argument('--kube-version', required=True, help='target Kubernetes version, e.g. 1.32.0')
    parser.add_argument('--capture-intent', type=Path, help='optional gateway-merge-intent.json; mounts the Secret and seeds capture registries')
    parser.add_argument('output', type=Path, help='new output directory')
    args = parser.parse_args()
    out, ns = args.output.resolve(), args.namespace
    if out.exists():
        raise ValueError(f'Output already exists: {out}')
    if len(ns) > 47:
        raise ValueError('Namespace too long for the Chart gateway label')
    chart_lock, images = lock('chart'), lock('images')
    version = chart_lock['version']
    if version != images['version']:
        raise ValueError('Chart and image locks must describe the same release')
    chart = check_bundle(chart_lock['chart'])
    plugin_url = f'http://higress-plugin-server.{ns}.svc/plugins/${{name}}/${{version}}/plugin.wasm'
    values = {'global': {'hub': args.registry, 'watchNamespace': ns, 'ingressClass': args.ingress_class},
              'higress-core': {'gateway': {}, 'controller': {}, 'pluginServer': {}},
              'higress-console': {'image': {'repository': args.registry + '/higress/console'},
                                  'pluginServer': {'urlPattern': plugin_url}}}
    if args.pull_secret:
        refs = [{'name': args.pull_secret}]
        for component in [*values['higress-core'].values(), values['higress-console']]:
            component['imagePullSecrets'] = refs
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.higress-render-', dir=out.parent) as directory:
        work = Path(directory)
        dest = work / 'delivery'
        dest.mkdir()
        write_json(dest / 'site-values.json', values)
        crds = subprocess.check_output(['helm', 'show', 'crds', str(chart)])
        (dest / '01-crds.yaml').write_bytes(crds)
        base = subprocess.check_output(['helm', 'template', 'higress', str(chart), '--namespace', ns,
                        '--kube-version', args.kube_version, '-f', str(HERE / 'private-values.yaml'),
                        '-f', str(dest / 'site-values.json')])
        (work / 'base.yaml').write_bytes(base)
        # Set the official Console's initialized flag for its demo '/' route only;
        # do not disable admin setup, change Console code, or expose it as a business route.
        config = resource('v1', 'ConfigMap', 'higress-console', ns, data={'route.default.initialized': 'true'})
        # Console owns this mutable Secret after bootstrap; exclude it from recurring applies/prune.
        secret = resource('v1', 'Secret', 'higress-console', ns, **{'$patch': 'delete'})
        patches = [{'patch': json.dumps(obj)} for obj in (config, secret)]
        registries = []
        if args.capture_intent:
            patch, registries = capture_overlay(args.capture_intent, ns)
            patches.append({'patch': json.dumps(patch)})
        for row in images['images']:
            name = f'{args.registry}/higress/{row["name"]}'
            if f'{name}:{version}'.encode() not in base:
                raise ValueError(f'Expected Chart image not found: {name}:{version}')
        write_json(work / 'kustomization.yaml', {'apiVersion': 'kustomize.config.k8s.io/v1beta1',
            'kind': 'Kustomization', 'resources': ['base.yaml'], 'patches': patches,
            'images': [{'name': f'{args.registry}/higress/{row["name"]}', 'digest': row['digest']}
                       for row in images['images']]})
        manifests = subprocess.check_output(['kubectl', 'kustomize', str(work)])
        (dest / '03-higress.yaml').write_bytes(manifests)
        write_json(dest / '02-create-only.json', initial_resources(ns, plugin_url, registries, args.managed_by))
        dest.rename(out)
    print(out)


if __name__ == '__main__':
    main()
