#!/usr/bin/env python3
"""Render the approved deployment topology and gateway integration intent."""
import argparse
import json
from pathlib import Path
import re
from urllib.parse import urlsplit

from render_deployment import bundle as backend_bundle, REDIS_FIELDS
from render_collector_deployment import bundle as collector_bundle
from render_four_views_observers import bundle as observer_bundle

IMAGE = re.compile(r'[A-Za-z0-9._:/-]+@sha256:[a-f0-9]{64}')
LABEL = re.compile(r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?')
SHA = re.compile(r'[a-f0-9]{64}')
COOKIE = 'AI_PLATFORM_FRONTEND_SESSION'
CAPTURE_REGISTRIES = ('platform-capture-agent.internal', 'platform-trial-collector')
PLUGIN_KEYS = frozenset('''
PLATFORM_TRIAL_PLUGIN_URL PLATFORM_NATIVE_AI_PROXY_PLUGIN_URL PLATFORM_NATIVE_MCP_REST_PLUGIN_URL
PLATFORM_NATIVE_AI_SESSION_PLUGIN_URL PLATFORM_NATIVE_AI_LOAD_PLUGIN_URL
PLATFORM_NATIVE_GRANT_VALIDITY_PLUGIN_URL PLATFORM_LOCAL_RATE_LIMIT_PLUGIN_URL
PLATFORM_REQUEST_VALIDATION_PLUGIN_URL PLATFORM_STATIC_RESPONSE_PLUGIN_URL
PLATFORM_ERROR_RESPONSE_PLUGIN_URL PLATFORM_RESPONSE_CACHE_PLUGIN_URL PLATFORM_TOKEN_QUOTA_PLUGIN_URL
PLATFORM_IP_ACCESS_PLUGIN_URL PLATFORM_REQUEST_BLOCKING_PLUGIN_URL PLATFORM_MESSAGE_TRANSFORM_PLUGIN_URL
PLATFORM_TRAFFIC_TAG_PLUGIN_URL PLATFORM_MCP_METADATA_PLUGIN_URL PLATFORM_LIMIT_REQUEST_PLUGIN_URL
PLATFORM_LIMIT_TOKEN_PLUGIN_URL PLATFORM_LIMIT_STATISTICS_PLUGIN_URL PLATFORM_DATA_MASKING_PLUGIN_URL
PLATFORM_PATH_REWRITE_PLUGIN_URL PLATFORM_GATEWAY_ERROR_PLUGIN_URL PLATFORM_NATIVE_AUTH_BOUNDARY_PLUGIN_URL
PLATFORM_NATIVE_CAPTURE_PLUGIN_URL PLATFORM_NATIVE_EXISTING_GRANT_VALIDITY_PLUGIN_URL PLATFORM_OPERATION_SELECTOR_PLUGIN_URL
'''.split())
MODEL_BALANCER_KEY = 'PLATFORM_NATIVE_MODEL_BALANCER_URL'
MODEL_BALANCER_PATH = 'plugins/ai-load-balancer/2.0.3/plugin.wasm'
MODEL_BALANCER_SHA = 'e668c800ed7694257c08de71cfc4cffb24e19b40ac2d374b9eb8062edcf33c05'
OPTIONAL_PLUGIN_KEYS = frozenset({MODEL_BALANCER_KEY, 'PLATFORM_SCOPED_GOVERNANCE_PLUGIN_URL', 'PLATFORM_UPSTREAM_MODEL_PLUGIN_URL', 'PLATFORM_REQUEST_TARGET_BLOCK_PLUGIN_URL'})


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def checked_origin(value, https=False):
    require(isinstance(value, str) and not any(ch.isspace() for ch in value), 'Invalid origin')
    u = urlsplit(value)
    require(u.scheme in (('https',) if https else ('http', 'https')) and u.hostname
            and u.username is None and u.password is None and not (u.path or u.query or u.fragment)
            and u.port != 0 and not u.hostname.endswith('.invalid'), 'Use the target environment origin')
    return value


def named(kind, api, namespace, name, **values):
    return dict(apiVersion=api, kind=kind, metadata={'name': name, 'namespace': namespace}, **values)


def app_service(namespace, name, image, uid, env, health, extra_volumes=(), extra_mounts=()):
    require(isinstance(image, str) and IMAGE.fullmatch(image), 'All component images must be pinned by digest')
    labels = {'app.kubernetes.io/name': name}
    probe = {'httpGet': {'path': health, 'port': 'http'}, 'timeoutSeconds': 2}
    container = {'name': name, 'image': image, 'ports': [{'name': 'http', 'containerPort': 8080}],
                 'env': env, 'readinessProbe': dict(probe, periodSeconds=5),
                 'livenessProbe': dict(probe, periodSeconds=10),
                 'securityContext': {'readOnlyRootFilesystem': True, 'allowPrivilegeEscalation': False,
                                     'capabilities': {'drop': ['ALL']}},
                 'volumeMounts': [{'name': 'tmp', 'mountPath': '/tmp'}, *extra_mounts]}
    pod = {'automountServiceAccountToken': False,
           'securityContext': {'runAsNonRoot': True, 'runAsUser': uid, 'runAsGroup': uid,
                               'fsGroup': uid, 'seccompProfile': {'type': 'RuntimeDefault'}},
           'containers': [container],
           'volumes': [{'name': 'tmp', 'emptyDir': {'sizeLimit': '64Mi'}}, *extra_volumes]}
    return [
        named('Service', 'v1', namespace, name,
              spec={'selector': labels, 'ports': [{'name': 'http', 'port': 8080, 'targetPort': 'http'}]}),
        named('Deployment', 'apps/v1', namespace, name,
              spec={'replicas': 1, 'selector': {'matchLabels': labels},
                    'template': {'metadata': {'labels': labels}, 'spec': pod}}),
    ]


def value(name, text):
    return {'name': name, 'value': text}


def secret(name, source, key):
    return {'name': name, 'valueFrom': {'secretKeyRef': {'name': source, 'key': key}}}


def plugin_urls(index, artifact_origin):
    require(PLUGIN_KEYS <= set(index) <= PLUGIN_KEYS | OPTIONAL_PLUGIN_KEYS,
            'Artifact manifest must cover the current runtime settings')
    urls = {}
    for key, item in index.items():
        require(isinstance(item, dict) and set(item) == {'path', 'sha256'}, 'Invalid WASM index entry')
        path = item.get('path', '')
        digest = item.get('sha256', '')
        require(isinstance(digest, str) and SHA.fullmatch(digest), 'WASM SHA256 is required')
        if key == MODEL_BALANCER_KEY:
            require(path == MODEL_BALANCER_PATH and digest == MODEL_BALANCER_SHA,
                    'Native model dispatch requires the pinned official AI load balancer')
            continue  # Use the stock Higress plugin-server Service, not the mirror.
        require(isinstance(path, str) and (path == 'owned/' + digest + '.wasm' or (key not in OPTIONAL_PLUGIN_KEYS and
                re.fullmatch(r'plugins/[a-z0-9-]+/[0-9]+\.[0-9]+\.[0-9]+/plugin\.wasm', path))),
                'Invalid fixed WASM path')
        urls[key] = artifact_origin + '/' + path
    return urls


def capture_intent(c, collector_host, artifact):
    gateway = c['backend']['gatewayNamespace']
    selector = c['gatewaySelector']
    require(isinstance(selector, dict) and selector and all(
        isinstance(k, str) and isinstance(v, str) and v and re.fullmatch(r'[A-Za-z0-9_./-]+', k)
        and re.fullmatch(r'[A-Za-z0-9_.-]+', v) for k, v in selector.items()), 'Provide exact existing gateway workload labels')
    require(LABEL.fullmatch(c['gatewayCaptureSecret']), 'Invalid gateway capture Secret name')
    mount = '/etc/ai-platform/capture-tls'
    validation = {'trusted_ca': {'filename': mount + '/ca.crt'},
                  'match_typed_subject_alt_names': [{'san_type': 'DNS', 'matcher': {'exact': collector_host}}]}
    tls = {'name': 'envoy.transport_sockets.tls',
           'typed_config': {'@type': 'type.googleapis.com/envoy.extensions.transport_sockets.tls.v3.UpstreamTlsContext',
                            'sni': collector_host,
                            'common_tls_context': {'validation_context': validation, 'tls_certificates': [
                                {'certificate_chain': {'filename': mount + '/client.crt'},
                                 'private_key': {'filename': mount + '/client.key'}}]}}}
    clusters = ['outbound|18872||' + r + '.dns' for r in CAPTURE_REGISTRIES]
    patches = [{'applyTo': 'CLUSTER', 'match': {'context': 'GATEWAY', 'cluster': {'name': cluster}},
                'patch': {'operation': 'MERGE', 'value': {'transport_socket': tls}}} for cluster in clusters]
    observer = observer_bundle({'namespace': gateway, 'managedBy': c['backend']['managedBy'],
                                'capturePlugin': c['backend']['capturePlugin'], 'artifactUrl': artifact,
                                'collectorCluster': clusters[0], 'collectorAuthority': collector_host})
    for item in observer['items']:
        item['spec']['defaultConfig'].update(request_context=True, mcp_session_link=True)
    observer['items'].insert(0, named('EnvoyFilter', 'networking.istio.io/v1alpha3', gateway,
                                    'ai-platform-capture-mtls', spec={'workloadSelector': {'labels': selector},
                                                                     'configPatches': patches}))
    intent = {
        'gatewayNamespace': gateway, 'gatewayWorkloadLabels': selector,
        'bridgeName': c['backend']['bridgeName'],
        'mergeRegistries': [{'name': name, 'type': 'dns', 'domain': collector_host, 'port': 18872}
                            for name in CAPTURE_REGISTRIES],
        'gatewayPodVolume': {'name': 'ai-platform-capture-tls',
                             'secret': {'secretName': c['gatewayCaptureSecret'], 'defaultMode': 288,
                                        'items': [{'key': name, 'path': name} for name in ('ca.crt', 'client.crt', 'client.key')]}},
        'gatewayContainerVolumeMount': {'name': 'ai-platform-capture-tls', 'mountPath': mount, 'readOnly': True},
        'gatewayContainerEnvironment': [secret('PLATFORM_CAPTURE_KEY', c['gatewayCaptureSecret'], 'capture-token')],
    }
    return observer, intent


def configure_model_dispatch(config, model, artifacts, env, declarations, intent):
    require(isinstance(model, dict) and set(model) == {'replicaAdminOrigins'},
            'Supply one local admin origin per approved Higress replica')
    require(MODEL_BALANCER_KEY in artifacts, 'Native model dispatch requires the official artifact in the index')
    selector = config['gatewaySelector']
    label = selector.get('higress', '')
    require(selector.get('app') == 'higress-gateway' and re.fullmatch(r'[a-zA-Z0-9][a-zA-Z0-9_.-]{0,62}', label),
            'Native model dispatch requires the exact app and higress workload labels')
    origins = model['replicaAdminOrigins']
    def is_loopback(origin):
        if not isinstance(origin, str):
            return False
        port = re.fullmatch(r'http://127\.0\.0\.1:([1-9][0-9]{0,4})', origin)
        return port and int(port[1]) <= 65535
    require(isinstance(origins, list) and 2 <= len(origins) <= 8 and
            all(is_loopback(origin) for origin in origins) and len(set(origins)) == len(origins),
            'Use 2–8 distinct loopback-only admin origins in each backend Pod')
    ns = config['backend']['gatewayNamespace']
    url = f'http://higress-plugin-server.{ns}.svc/{MODEL_BALANCER_PATH}'
    env.update({MODEL_BALANCER_KEY: url,
                'PLATFORM_NATIVE_MODEL_GATEWAY_LABEL': label,
                'PLATFORM_MODEL_DISPATCH_REPLICA_ADMINS': ','.join(origins)})
    role = next(item for item in declarations if item['kind'] == 'Role')
    role['rules'].append({'apiGroups': ['networking.istio.io'], 'resources': ['envoyfilters'],
                          'verbs': ['get', 'create', 'update', 'delete']})
    intent['nativeModelDispatch'] = {
        'requiresPerPodPrivateAdminBridge': True,
        'replicaAdminOrigins': origins,
        'stockPluginServerUrl': url, 'stockPluginSha256': MODEL_BALANCER_SHA,
        'requiredWasmPlugins': ['model-mapper.internal', 'ai-statistics-2.0.3'],
    }


def render(config, artifacts):
    expected = {'backend', 'collector', 'webImage', 'marketOrigin', 'consolePublicOrigin',
                'consoleInternalOrigin', 'nativeConsoleSecret', 'wasmOrigin',
                'clusterDomain', 'gatewaySelector', 'gatewayCaptureSecret', 'nativeCaptureRoutes'}
    require(expected <= set(config) <= expected | {'nativeModelDispatch'}, 'Use all fields in group.settings.example.json')
    backend, collector = config['backend'], config['collector']
    require(REDIS_FIELDS <= set(backend), 'Supply the existing Redis connection and Secret reference')
    require(backend['authPlugin'] == 'key-auth.internal', 'Use the shared native Bearer authenticator')
    require(backend['namespace'] == collector['namespace'], 'Backend and collector share the event Secret')
    require(backend['namespace'] != backend['gatewayNamespace'], 'Use the approved platform and gateway namespaces')
    app = backend_bundle(backend)
    require('durableSharedClaim' not in collector, 'Shared durable capture requires the separate gateway transport plan')
    collector_declarations = collector_bundle(collector)
    require(LABEL.fullmatch(config['nativeConsoleSecret']), 'Invalid native management Secret name')
    market = checked_origin(config['marketOrigin'], https=True)
    public_console = checked_origin(config['consolePublicOrigin'], https=True)
    raw_console = checked_origin(config['consoleInternalOrigin'])
    require(len({market, public_console, raw_console, backend['gatewayOrigin']}) == 4,
            'Market, business gateway, protected Console origin and internal Console service must be distinct')
    wasm_origin = checked_origin(config['wasmOrigin'])
    domain = config['clusterDomain']
    require(len(domain) <= 253 and all(LABEL.fullmatch(p) for p in domain.split('.')), 'Invalid cluster DNS suffix')
    urls = plugin_urls(artifacts, wasm_origin)
    native_routes = config['nativeCaptureRoutes']
    require(isinstance(native_routes, list) and len(native_routes) <= 64
            and all(isinstance(name, str) and len(name) <= 63 and
                    re.fullmatch(r'[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?', name) and '..' not in name for name in native_routes)
            and len(native_routes) == len(set(native_routes)),
            'Use a list of reviewed existing route names')
    ns = backend['namespace']
    target = 'http://ai-platform-backend.' + ns + '.svc.' + domain + ':8080'
    collector_host = 'ai-platform-collector.' + ns + '.svc.' + domain
    declarations = app['items']
    env = next(item['data'] for item in declarations if item['kind'] == 'ConfigMap')
    env.update(urls)
    env.update({
        'PLATFORM_NATIVE_SHARED_AUTH': 'true', 'PLATFORM_NATIVE_CONSOLE_ORIGIN': raw_console,
        'SERVER_SERVLET_SESSION_COOKIE_NAME': COOKIE, 'PLATFORM_TRIAL_ENABLED': 'true',
        'PLATFORM_TRIAL_COLLECTOR_HOST': collector_host, 'PLATFORM_TRIAL_COLLECTOR_PORT': '18872',
        'PLATFORM_CAPTURE_FOUR_VIEWS_ENABLED': 'true', 'PLATFORM_CAPTURE_MCP_SESSION_LINK_ENABLED': 'true',
        'PLATFORM_CAPTURE_REQUEST_CONTEXT_ENABLED': 'true', 'PLATFORM_NATIVE_CAPTURE_ROUTES': ','.join(native_routes),
        'PLATFORM_NATIVE_EXISTING_CAPABILITY_REQUESTS_ENABLED': 'true',
        'PLATFORM_NATIVE_EXISTING_MODEL_REQUESTS_ENABLED': 'true',
        'PLATFORM_NATIVE_EXISTING_MCP_REQUESTS_ENABLED': 'true',
        'CREDENTIAL_PROBE_SERVICE_HOST': 'ai-platform-backend.' + ns + '.svc.' + domain,
    })
    container = next(item for item in declarations if item['kind'] == 'Deployment')['spec']['template']['spec']['containers'][0]
    container['env'] = [e for e in container['env'] if e['name'] != 'COLLECTOR_TOKEN']
    console_secret = config['nativeConsoleSecret']
    container['env'].extend([
        secret('COLLECTOR_TOKEN', collector['secretName'], 'backend-token'),
        secret('PLATFORM_TRIAL_CAPTURE_KEY', collector['secretName'], 'capture-token'),
        secret('PLATFORM_NATIVE_CONSOLE_USERNAME', console_secret, 'username'),
        secret('PLATFORM_NATIVE_CONSOLE_PASSWORD', console_secret, 'password'),
    ])
    declarations.extend(collector_declarations['items'])
    declarations.extend(app_service(ns, 'ai-platform-frontend', config['webImage'], 101,
                                    [value('PLATFORM_BACKEND_ORIGIN', target)], '/'))
    gateway, intent = capture_intent(config, collector_host, urls['PLATFORM_NATIVE_CAPTURE_PLUGIN_URL'])
    model = config.get('nativeModelDispatch')
    if model is not None:
        configure_model_dispatch(config, model, artifacts, env, declarations, intent)
    intent['groupEndpoints'] = {
        'market': {'origin': market, 'upstream': 'ai-platform-frontend:8080'},
        'console': {'origin': public_console, 'upstream': raw_console, 'access': 'SUPER_ADMIN_ONLY'},
        'collectorEvents': {'url': collector['backendEventUrl'], 'upstream': 'ai-platform-backend:8080'},
        'businessGateway': {'origin': backend['gatewayOrigin'], 'upstream': 'existing Higress gateway'},
    }
    return {'platform.json': app, 'gateway-capture.json': gateway, 'gateway-merge-intent.json': intent}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('settings', type=Path)
    parser.add_argument('--artifacts', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    try:
        rendered = render(json.loads(args.settings.read_text()), json.loads(args.artifacts.read_text()))
    except (TypeError, KeyError, ValueError) as exc:
        raise SystemExit('Group deployment settings are invalid: ' + str(exc)) from None
    args.output.mkdir(parents=True, exist_ok=False)
    for name, document in rendered.items():
        (args.output / name).write_text(json.dumps(document, indent=2) + '\n')
    print('Deployment declarations and merge intent generated.')


if __name__ == '__main__':
    main()
