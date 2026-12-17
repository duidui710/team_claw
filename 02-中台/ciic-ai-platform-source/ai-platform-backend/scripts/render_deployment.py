#!/usr/bin/env python3
"""Validate non-secret deployment settings and emit Kubernetes JSON; never apply."""
import argparse, json, pathlib, re
from urllib.parse import urlsplit, parse_qs

FIELDS = {'namespace', 'gatewayNamespace', 'image', 'clusterId', 'ingressClass',
          'managedBy', 'gatewayOrigin', 'databaseUrl', 'databaseUser', 'ossEndpoint',
          'ossBucket', 'secretName', 'gatewayCaConfigMap', 'paasCaConfigMap', 'authPlugin',
          'capturePlugin', 'bridgeName'}
REDIS_FIELDS = {'governanceRedisHost', 'governanceRedisPort', 'governanceRedisSecretName',
                'governanceRedisSecretKey'}
REGISTRY_FIELDS = {'controllerRegistryOrigin'}
REST_MCP_REPLICA_FIELD = 'restMcpReplicaOrigins'
REST_MCP_REPLICA_ENV = 'CAPABILITY_NATIVE_REST_MCP_REPLICA_ORIGINS'


def rest_mcp_replica_origins(value, gateway_origin):
    def origin(raw):
        u = urlsplit(raw)
        if (not raw.startswith('https://') or any(ch.isspace() for ch in raw)
                or u.hostname is None or u.hostname.endswith('.') or u.port == 0
                or u.username is not None or u.password is not None or u.netloc.endswith(':')
                or '?' in raw or '#' in raw or u.path
                or re.fullmatch(r'[a-zA-Z0-9.-]+|[0-9a-fA-F:.]+', u.hostname) is None):
            raise ValueError('REST MCP checks require HTTPS origins without paths, credentials or extra parameters')
        return u.hostname, u.port or 443

    origins = [part.strip() for part in value.split(',')]
    endpoints = [origin(part) for part in origins]
    if (not 2 <= len(endpoints) <= 16 or len(set(endpoints)) != len(endpoints)
            or origin(gateway_origin) in endpoints or ('kubernetes.default.svc', 443) in endpoints):
        raise ValueError('REST MCP checks require 2–16 distinct replica origins, not the shared gateway or Kubernetes API')
    return ','.join(origins)

def validate(c):
    def require(ok, message):
        if not ok:
            raise ValueError(message)
    require(FIELDS <= set(c) <= FIELDS | REDIS_FIELDS | REGISTRY_FIELDS | {REST_MCP_REPLICA_FIELD, 'aiProxyPluginUrl', 'grantValidityPluginUrl', 'aiSessionPluginUrl', 'requestValidationPluginUrl', 'operationSelectorPluginUrl', 'upstreamModelPluginUrl', 'ipAccessPluginUrl', 'requestBlockingPluginUrl','requestTargetBlockPluginUrl','messageTransformPluginUrl','fourViewsCaptureEnabled','trafficTagPluginUrl','errorResponsePluginUrl','staticResponsePluginUrl','mcpMetadataPluginUrl','aiLoadPluginUrl','mcpRestPluginUrl','localRateLimitPluginUrl','dataMaskingPluginUrl','pathRewritePluginUrl','gatewayErrorPluginUrl'}, 'Settings fields missing or unknown; secrets are not settings')
    require(all(isinstance(v, str) and v and '\n' not in v for v in c.values()), 'Settings must be nonempty strings')
    require(not any('REPLACE' in v or '.invalid' in v for v in c.values()), 'Example placeholders must be replaced')
    if REST_MCP_REPLICA_FIELD in c:
        rest_mcp_replica_origins(c[REST_MCP_REPLICA_FIELD], c['gatewayOrigin'])
    if 'controllerRegistryOrigin' in c:
        registry = urlsplit(c['controllerRegistryOrigin'])
        require(registry.scheme in ('http', 'https') and registry.hostname and
                not (registry.username or registry.password or registry.path or registry.query or registry.fragment) and
                (registry.port is None or 1 <= registry.port <= 65535), 'Invalid Higress controller service directory origin')
    if REDIS_FIELDS & c.keys():
        require(REDIS_FIELDS <= c.keys(), 'Governance Redis needs a host, port and Secret key reference')
        dns_label = r'[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?'
        host = c['governanceRedisHost']
        secret = c['governanceRedisSecretName']
        port = c['governanceRedisPort']
        labels = host.split('.')
        require(len(host) <= 253 and len(labels) >= 2 and re.fullmatch(r'[A-Za-z]{2,63}', labels[-1])
                and all(re.fullmatch(dns_label, label) for label in labels),
                'Governance Redis requires a private DNS hostname, not a literal IP address')
        require(re.fullmatch(r'[1-9][0-9]{0,4}', port) and int(port) <= 65535,
                'Governance Redis port must be between 1 and 65535')
        require(secret == secret.lower() and len(secret) <= 253 and
                all(re.fullmatch(dns_label, label) for label in secret.split('.')) and
                re.fullmatch(r'[A-Za-z0-9._-]{1,253}', c['governanceRedisSecretKey']),
                'Invalid governance Redis Secret key reference')
    if 'fourViewsCaptureEnabled' in c:
        require(c['fourViewsCaptureEnabled'] in ('true','false') and (c['fourViewsCaptureEnabled']=='false' or len(c['capturePlugin'])<=54), 'Four-view flag must be true/false and observer name must fit DNS label')
    if 'messageTransformPluginUrl' in c:require(c.get('fourViewsCaptureEnabled')=='true','Transformation requires declared four-view observers')
    pinned_policies = {'localRateLimitPluginUrl': '094192da73ede867eac11edf3f2bd2d4463d05d1cbfb1976f9b062ece809d998', 'dataMaskingPluginUrl': 'f0cf4785fec639e3d97350913b2e319fc5e1e7272183a21311493690577f2768', 'pathRewritePluginUrl': '8bb0d99457f4bc698fa77bc54b47448bd303552c80ca7397321743e57b11abb7', 'gatewayErrorPluginUrl': '23683c416ca58dfa58c529ef08ab0f7d96cdd2441ccc6b9907610694d28a298a'}
    for field, digest in pinned_policies.items():
        if field in c:
            plugin=urlsplit(c[field])
            require(plugin.scheme in ('http','https') and plugin.hostname and not plugin.username and not plugin.password and not plugin.query and not plugin.fragment and '..' not in plugin.path.split('/') and plugin.path.endswith('/'+digest+'.wasm'), 'Fixed verified artifact required: '+field)
            if field!='localRateLimitPluginUrl':require(c.get('fourViewsCaptureEnabled')=='true', 'Full original capture required: '+field)
    if 'mcpRestPluginUrl' in c:
        plugin=urlsplit(c['mcpRestPluginUrl'])
        require(plugin.scheme in ('http','https') and plugin.hostname and not plugin.username and not plugin.password and not plugin.query and not plugin.fragment and '..' not in plugin.path.split('/') and plugin.path.endswith('/7fd30274ecd5d52b5f3ec831368425b299a752f0565f4e8563f27cb82f07c687.wasm'),'REST MCP requires the native artifact actually verified for this release')
        require(c.get('fourViewsCaptureEnabled')=='true','REST MCP requires full original and local-reply capture')
    if 'aiLoadPluginUrl' in c:
        plugin=urlsplit(c['aiLoadPluginUrl'])
        require(plugin.scheme in ('http','https') and plugin.hostname and not plugin.username and not plugin.password and not plugin.query and not plugin.fragment and '..' not in plugin.path.split('/') and plugin.path.endswith('/e668c800ed7694257c08de71cfc4cffb24e19b40ac2d374b9eb8062edcf33c05.wasm'),'AI load requires the native artifact actually verified for this release')
        require(c.get('fourViewsCaptureEnabled')=='true' and 'messageTransformPluginUrl' in c,'AI load requires four views and reserved-header sanitizer')
    if 'mcpMetadataPluginUrl' in c:
        plugin=urlsplit(c['mcpMetadataPluginUrl'])
        require(plugin.scheme in ('http','https') and plugin.hostname and not plugin.username and not plugin.password and not plugin.query and not plugin.fragment and '..' not in plugin.path.split('/') and re.fullmatch(r'.*/(?:json-converter|jsonrpc-converter)/2\.0\.3/plugin\.wasm',plugin.path), 'MCP metadata requires fixed native artifact URL')
        require(c.get('fourViewsCaptureEnabled')=='true' and 'messageTransformPluginUrl' in c,'MCP metadata requires declared four-view capture and reserved-header sanitizer')
    for field in ['errorResponsePluginUrl','staticResponsePluginUrl']:
      if c.get(field):
        value = c[field]
        require(isinstance(value, str) and re.fullmatch(r'https?://[^\s?#]+/[a-f0-9]{64}\.wasm', value) is not None, 'Error response artifact must use an immutable SHA256 URL')
        plugin = urlsplit(value)
        require(plugin.hostname and not plugin.username and not plugin.password and '..' not in plugin.path.split('/'), 'Error response artifact URL cannot contain credentials or traversal')
        require(c.get('fourViewsCaptureEnabled') == 'true', 'Error response requires four-view capture')
    for field, path in [('trafficTagPluginUrl','traffic-tag/2.0.3'),('messageTransformPluginUrl','transformer/2.0.3'),('ipAccessPluginUrl','ip-restriction/2.0.3'),('requestBlockingPluginUrl','request-block/2.0.0')]:
        if field in c:
            plugin = urlsplit(c[field])
            require(plugin.scheme in ('http','https') and plugin.hostname and not plugin.username and not plugin.password and not plugin.query and not plugin.fragment and plugin.path.endswith('/'+path+'/plugin.wasm'), 'Entry protection requires fixed native artifact URL')
    if 'requestTargetBlockPluginUrl' in c:
        value = c['requestTargetBlockPluginUrl']
        require(isinstance(value, str) and re.fullmatch(r'https?://[^\s/?#]+/(?:[A-Za-z0-9_-]+/)*[a-f0-9]{64}\.wasm', value),
                'Exact request-target extension requires an immutable SHA256 URL')
        plugin = urlsplit(value)
        require(plugin.hostname and plugin.username is None and plugin.password is None,
                'Exact request-target extension URL cannot contain credentials')
    if 'requestValidationPluginUrl' in c:
        plugin = urlsplit(c['requestValidationPluginUrl'])
        require(plugin.scheme in ('http', 'https') and plugin.hostname and not plugin.username and not plugin.password and not plugin.query and not plugin.fragment and re.fullmatch(r'.*/[a-f0-9]{64}\.wasm', plugin.path), 'Request validation requires immutable adapter SHA filename')
    for field in ('operationSelectorPluginUrl', 'upstreamModelPluginUrl'):
        if field in c:
            plugin = urlsplit(c[field])
            require(plugin.scheme in ('http', 'https') and plugin.hostname and not plugin.username and not plugin.password
                    and not plugin.query and not plugin.fragment and '..' not in plugin.path.split('/')
                    and re.fullmatch(r'.*/[a-f0-9]{64}\.wasm', plugin.path), field + ' requires an immutable adapter SHA filename')
    if 'aiProxyPluginUrl' in c:
        plugin = urlsplit(c['aiProxyPluginUrl'])
        require(plugin.scheme in ('http', 'https') and plugin.hostname and not plugin.username and not plugin.password and not plugin.query and not plugin.fragment,
                'AI proxy artifact must be an HTTP(S) URL without credentials or query')
        require(re.fullmatch(r'/plugins/ai-proxy/[0-9]+\.[0-9]+\.[0-9]+/plugin\.wasm', plugin.path), 'AI proxy artifact requires a fixed version path')
    if 'aiSessionPluginUrl' in c:
        plugin = urlsplit(c['aiSessionPluginUrl'])
        require(plugin.scheme in ('http', 'https') and plugin.hostname and not plugin.username and not plugin.password and not plugin.query and not plugin.fragment and re.fullmatch(r'.*/[a-f0-9]{64}\.wasm', plugin.path) and '..' not in plugin.path.split('/'), 'AI session artifact requires an immutable SHA256 filename without credentials')
    if 'grantValidityPluginUrl' in c:
        plugin = urlsplit(c['grantValidityPluginUrl'])
        require(plugin.scheme in ('http', 'https') and plugin.hostname and not plugin.username and not plugin.password and not plugin.query and not plugin.fragment and re.fullmatch(r'.*/[a-f0-9]{64}\.wasm', plugin.path), 'Grant validity artifact requires an immutable SHA256 filename')
        query = parse_qs(c['databaseUrl'].partition('?')[2], keep_blank_values=True)
        require(query.get('serverTimezone') == ['UTC'] or query.get('connectionTimeZone') == ['UTC'], 'Grant validity requires explicit JDBC UTC timezone')
    for key in FIELDS - {'image', 'clusterId', 'gatewayOrigin', 'databaseUrl', 'databaseUser', 'ossEndpoint'}:
        require(len(c[key]) <= 63 and re.fullmatch(r'[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?', c[key]) and '..' not in c[key], 'Invalid resource name: ' + key)
    for key in ('namespace', 'gatewayNamespace'):
        require('.' not in c[key], 'Namespace must be a DNS label')
    require(re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,63}', c['clusterId']), 'Invalid stable cluster identifier')
    require(re.fullmatch(r'[a-zA-Z0-9._:/-]+@sha256:[a-f0-9]{64}', c['image']), 'Backend image must be pinned by SHA256')
    for key in ('gatewayOrigin', 'ossEndpoint'):
        u = urlsplit(c[key])
        require(u.scheme == 'https' and u.hostname and not u.username and not u.password and not u.query and not u.fragment and not u.path, 'HTTPS origin required: ' + key)
        try:
            u.port
        except ValueError:
            raise ValueError('Invalid origin port: ' + key) from None
    url = c['databaseUrl']
    require(url.startswith('jdbc:mysql://'), 'MySQL-compatible database URL required')
    db = urlsplit(url[5:])
    require(db.hostname and db.path not in ('', '/') and not db.username and not db.password and not db.fragment, 'Database host and schema required, without embedded credentials')
    params = parse_qs(db.query, keep_blank_values=True)
    require(params.get('sslMode') == ['VERIFY_IDENTITY'], 'Database URL must verify TLS identity exactly once')
    require(not any(k.lower() in ('user', 'password', 'trustcertificatekeystorepassword', 'clientcertificatekeystorepassword') for k in params), 'Database credentials belong in Secret, not URL')
    require(not any(k.lower() in ('usessl', 'verifyservercertificate', 'requireSSL'.lower(), 'trustservercertificate') for k in params), 'Conflicting legacy database TLS options are not permitted')
    require(re.fullmatch(r'[A-Za-z0-9_@.-]{1,128}', c['databaseUser']), 'Invalid database user')
    return c

def bundle(c):
    validate(c)
    ns, gw = c['namespace'], c['gatewayNamespace']
    app, sa = 'ai-platform-backend', 'ai-platform-manager'
    labels = {'app.kubernetes.io/name': app}
    def obj(api, kind, name, namespace, **body):
        return dict(apiVersion=api, kind=kind, metadata={'name': name, 'namespace': namespace}, **body)
    settings = {
        'SERVER_ADDRESS': '0.0.0.0', 'SERVER_PORT': '8080',
        'SERVER_SERVLET_SESSION_COOKIE_SECURE': 'true',
        # Public trust anchors only; the fixed password provides no secrecy.
        'JAVA_TOOL_OPTIONS': '-Djavax.net.ssl.trustStore=/var/run/paas-ca/truststore.p12 -Djavax.net.ssl.trustStoreType=PKCS12 -Djavax.net.ssl.trustStorePassword=changeit',
        'SPRING_DATASOURCE_URL': c['databaseUrl'], 'SPRING_DATASOURCE_USERNAME': c['databaseUser'],
        'CONTENT_STORAGE_BACKEND': 'aliyun-oss', 'OSS_ENDPOINT': c['ossEndpoint'],
        'OSS_BUCKET': c['ossBucket'], 'OSS_PREFIX': 'platform-content/',
        'CAPABILITY_NATIVE_MODE': 'KUBERNETES', 'CAPABILITY_NATIVE_CLUSTER_ID': c['clusterId'],
        'CAPABILITY_NATIVE_API_URL': 'https://kubernetes.default.svc',
        'CAPABILITY_NATIVE_GATEWAY_URL': c['gatewayOrigin'], 'CAPABILITY_NATIVE_NAMESPACE': gw,
        'CAPABILITY_NATIVE_INGRESS_CLASS': c['ingressClass'], 'CAPABILITY_NATIVE_MANAGED_BY': c['managedBy'],
        'CAPABILITY_NATIVE_AUTH_PLUGIN': c['authPlugin'], 'CAPABILITY_NATIVE_CAPTURE_PLUGIN': c['capturePlugin'],
        'CAPABILITY_NATIVE_BRIDGE_NAME': c['bridgeName'],
        'CAPABILITY_NATIVE_TOKEN_FILE': '/var/run/native-api/token',
        'CAPABILITY_NATIVE_CA_FILE': '/var/run/native-api/ca.crt',
        'CAPABILITY_NATIVE_GATEWAY_CA_FILE': '/var/run/gateway-ca/ca.crt',
        'CREDENTIAL_KUBERNETES_ENABLED': 'true', 'CREDENTIAL_AUTO_ENROLL': 'true',
        'CREDENTIAL_PROBE_SERVICE_HOST': app + '.' + ns + '.svc.cluster.local',
        'CREDENTIAL_PROBE_SERVICE_PORT': '8080',
    }
    secrets = ['DB_PASSWORD', 'ADMIN_PASSWORD', 'VAULT_KEY', 'FINGERPRINT_KEY',
               'COLLECTOR_TOKEN', 'OSS_ACCESS_ID', 'OSS_ACCESS_SECRET']
    secret_env = [{'name': key, 'valueFrom': {'secretKeyRef': {'name': c['secretName'], 'key': key}}}
                  for key in secrets]
    if 'governanceRedisHost' in c:
        settings['PLATFORM_LIMIT_REDIS_HOST'] = c['governanceRedisHost']
        settings['PLATFORM_LIMIT_REDIS_PORT'] = c['governanceRedisPort']
        secret_env.append({'name': 'PLATFORM_LIMIT_REDIS_PASSWORD', 'valueFrom': {'secretKeyRef': {
            'name': c['governanceRedisSecretName'], 'key': c['governanceRedisSecretKey']}}})
    if REST_MCP_REPLICA_FIELD in c:
        settings[REST_MCP_REPLICA_ENV] = rest_mcp_replica_origins(c[REST_MCP_REPLICA_FIELD], c['gatewayOrigin'])
    if 'controllerRegistryOrigin' in c:
        settings['CAPABILITY_NATIVE_REGISTRY_ORIGIN'] = c['controllerRegistryOrigin']
    if 'fourViewsCaptureEnabled' in c:settings['PLATFORM_CAPTURE_FOUR_VIEWS_ENABLED']=c['fourViewsCaptureEnabled']
    for field, name in [('localRateLimitPluginUrl','PLATFORM_LOCAL_RATE_LIMIT_PLUGIN_URL'),('dataMaskingPluginUrl','PLATFORM_DATA_MASKING_PLUGIN_URL'),('pathRewritePluginUrl','PLATFORM_PATH_REWRITE_PLUGIN_URL'),('gatewayErrorPluginUrl','PLATFORM_GATEWAY_ERROR_PLUGIN_URL'),('mcpRestPluginUrl','PLATFORM_NATIVE_MCP_REST_PLUGIN_URL'),('mcpMetadataPluginUrl','PLATFORM_MCP_METADATA_PLUGIN_URL'),('staticResponsePluginUrl','PLATFORM_STATIC_RESPONSE_PLUGIN_URL'),('errorResponsePluginUrl','PLATFORM_ERROR_RESPONSE_PLUGIN_URL'),('trafficTagPluginUrl','PLATFORM_TRAFFIC_TAG_PLUGIN_URL'),('messageTransformPluginUrl','PLATFORM_MESSAGE_TRANSFORM_PLUGIN_URL'),('ipAccessPluginUrl','PLATFORM_IP_ACCESS_PLUGIN_URL'),('requestBlockingPluginUrl','PLATFORM_REQUEST_BLOCKING_PLUGIN_URL'),('requestTargetBlockPluginUrl','PLATFORM_REQUEST_TARGET_BLOCK_PLUGIN_URL')]:
        if field in c:settings[name]=c[field]
    if 'requestValidationPluginUrl' in c:
        settings['PLATFORM_REQUEST_VALIDATION_PLUGIN_URL'] = c['requestValidationPluginUrl']
    if 'grantValidityPluginUrl' in c:
        settings['PLATFORM_NATIVE_GRANT_VALIDITY_PLUGIN_URL'] = c['grantValidityPluginUrl']
    if 'operationSelectorPluginUrl' in c:
        settings['PLATFORM_OPERATION_SELECTOR_PLUGIN_URL'] = c['operationSelectorPluginUrl']
    if 'upstreamModelPluginUrl' in c:
        settings['PLATFORM_UPSTREAM_MODEL_PLUGIN_URL'] = c['upstreamModelPluginUrl']
    if 'aiProxyPluginUrl' in c:
        settings['PLATFORM_NATIVE_AI_PROXY_PLUGIN_URL'] = c['aiProxyPluginUrl']
    if 'aiLoadPluginUrl' in c:
        settings['PLATFORM_NATIVE_AI_LOAD_PLUGIN_URL']=c['aiLoadPluginUrl']
    if 'aiSessionPluginUrl' in c:
        settings['PLATFORM_NATIVE_AI_SESSION_PLUGIN_URL'] = c['aiSessionPluginUrl']
    identity = {'name': 'native-api-identity', 'projected': {'defaultMode': 288, 'sources': [
        {'serviceAccountToken': {'path': 'token', 'expirationSeconds': 3600}},
        {'configMap': {'name': 'kube-root-ca.crt', 'items': [{'key': 'ca.crt', 'path': 'ca.crt'}]}}]}}
    probe = {'httpGet': {'path': '/health', 'port': 'http'}, 'timeoutSeconds': 2}
    container = {'name': 'backend', 'image': c['image'], 'imagePullPolicy': 'IfNotPresent',
        'ports': [{'name': 'http', 'containerPort': 8080}],
        'envFrom': [{'configMapRef': {'name': app + '-config'}}],
        'env': secret_env,
        'resources': {'requests': {'cpu': '250m', 'memory': '512Mi'}, 'limits': {'cpu': '2', 'memory': '768Mi'}},
        'securityContext': {'allowPrivilegeEscalation': False, 'readOnlyRootFilesystem': True,
                            'capabilities': {'drop': ['ALL']}},
        'volumeMounts': [{'name': 'native-api-identity', 'mountPath': '/var/run/native-api', 'readOnly': True},
                        {'name': 'gateway-ca', 'mountPath': '/var/run/gateway-ca', 'readOnly': True},
                        {'name': 'paas-ca', 'mountPath': '/var/run/paas-ca', 'readOnly': True},
                        {'name': 'tmp', 'mountPath': '/tmp'}],
        'startupProbe': dict(probe, periodSeconds=5, failureThreshold=60),
        'readinessProbe': dict(probe, periodSeconds=5, failureThreshold=3),
        'livenessProbe': dict(probe, periodSeconds=10, failureThreshold=6)}
    items = [
        obj('v1', 'ServiceAccount', sa, ns, automountServiceAccountToken=False),
        obj('rbac.authorization.k8s.io/v1', 'Role', 'ai-platform-capability-manager', gw, rules=[
            {'apiGroups': [''], 'resources': ['services'], 'verbs': ['list']},
            {'apiGroups': [''], 'resources': ['configmaps'], 'resourceNames': ['higress-config'], 'verbs': ['get', 'update']},
            {'apiGroups': ['networking.k8s.io'], 'resources': ['ingresses'], 'verbs': ['get', 'list', 'create', 'update', 'delete']},
            # Revision AI proxies require creation/deletion in the dedicated gateway namespace.
            # The connection/adapter additionally enforce generated names and ownership.
            {'apiGroups': ['extensions.higress.io'], 'resources': ['wasmplugins'], 'verbs': ['get', 'list', 'create', 'update', 'delete']},
            {'apiGroups': ['networking.higress.io'], 'resources': ['mcpbridges'], 'resourceNames': [c['bridgeName']], 'verbs': ['get', 'update']}]),
        obj('rbac.authorization.k8s.io/v1', 'RoleBinding', 'ai-platform-capability-manager', gw,
            subjects=[{'kind': 'ServiceAccount', 'name': sa, 'namespace': ns}],
            roleRef={'apiGroup': 'rbac.authorization.k8s.io', 'kind': 'Role', 'name': 'ai-platform-capability-manager'}),
        obj('v1', 'ConfigMap', app + '-config', ns, data=settings),
        obj('v1', 'Service', app, ns, spec={'selector': labels, 'ports': [{'name': 'http', 'port': 8080, 'targetPort': 'http'}]}),
        obj('apps/v1', 'Deployment', app, ns, spec={'replicas': 1,
            'strategy': {'type': 'RollingUpdate', 'rollingUpdate': {'maxUnavailable': 0, 'maxSurge': 1}},
            'selector': {'matchLabels': labels}, 'template': {'metadata': {'labels': labels}, 'spec': {
                'serviceAccountName': sa, 'automountServiceAccountToken': False, 'terminationGracePeriodSeconds': 60,
                'securityContext': {'runAsNonRoot': True, 'runAsUser': 10001, 'runAsGroup': 10001,
                                    'fsGroup': 10001, 'seccompProfile': {'type': 'RuntimeDefault'}},
                'containers': [container], 'volumes': [identity,
                    {'name': 'gateway-ca', 'configMap': {'name': c['gatewayCaConfigMap']}},
                    {'name': 'paas-ca', 'configMap': {'name': c['paasCaConfigMap']}},
                    {'name': 'tmp', 'emptyDir': {'sizeLimit': '128Mi'}}]}}}),
    ]
    return {'apiVersion': 'v1', 'kind': 'List', 'items': items}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('settings', type=pathlib.Path)
    parser.add_argument('--output', type=pathlib.Path)
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    try:
        result = bundle(json.loads(args.settings.read_text()))
    except (ValueError, OSError, TypeError):
        # Never echo a settings value: an operator may have pasted a password.
        raise SystemExit('Invalid deployment settings; check placeholders, names, digest, HTTPS/TLS and Secret references') from None
    if args.check:
        print('Deployment settings valid; no cluster changes made')
    elif args.output:
        args.output.write_text(json.dumps(result, indent=2) + '\n')
        print('Deployment declarations written; not applied')
    else:
        print(json.dumps(result, indent=2))

if __name__ == '__main__':
    main()
