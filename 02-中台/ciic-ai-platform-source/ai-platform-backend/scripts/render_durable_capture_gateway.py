#!/usr/bin/env python3
"""Render an OFFLINE candidate for a dedicated, disconnected stock Higress gateway.

Never applies or exposes the candidate, migrates routes, or asserts that xDS
programmed the guard. Keep the entry disconnected until effective configuration
and production-storage fault checks pass. The shared/mixed-mode renderer and
Market publication path must not opt into this bundle implicitly.
"""
import argparse
import json
import pathlib
import re
from urllib.parse import urlsplit

from durable_capture_router_guard import GATE_NAME, envoy_filter_spec

NAME = re.compile(r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?')
LABEL_KEY = re.compile(r'(?:[a-z0-9.-]+/)?[A-Za-z0-9](?:[A-Za-z0-9_.-]{0,61}[A-Za-z0-9])?')
ARTIFACT = re.compile(r'.*/([a-f0-9]{64})\.wasm')
ID = re.compile(r'[A-Za-z0-9_-]{1,64}')
ROUTE = re.compile(r'[A-Za-z0-9_.-]{1,256}')
TLS_DIR = '/etc/ai-platform/capture-durable-tls'
TLS_PORT = 18872


def dns(value):
    return isinstance(value, str) and 1 <= len(value) <= 253 and all(NAME.fullmatch(label) for label in value.split('.'))


def bundle(settings):
    fields = {'namespace', 'managedBy', 'dedicatedGatewaySelector', 'artifactUrl', 'collectorServiceDns', 'routes'}
    if type(settings) is not dict or set(settings) != fields:
        raise ValueError('Exact offline settings are required')
    ns, owner = (settings[k] for k in ('namespace', 'managedBy'))
    if not all(isinstance(v, str) and NAME.fullmatch(v) for v in (ns, owner)):
        raise ValueError('Invalid namespace or owner')
    selector = settings['dedicatedGatewaySelector']
    # The dedicated marker must be on the workload template. It is deliberately
    # not the only label: the actual gateway workload must be identified too.
    if (type(selector) is not dict or len(selector) < 2 or selector.get('platform.ciic.com/dedicated-durable-capture') != 'true'
            or any(not (isinstance(k, str) and isinstance(v, str) and LABEL_KEY.fullmatch(k)
                        and re.fullmatch(r'[A-Za-z0-9](?:[A-Za-z0-9_.-]{0,61}[A-Za-z0-9])?', v)) for k, v in selector.items())):
        raise ValueError('An explicitly marked dedicated gateway is required')
    artifact = settings['artifactUrl']
    parsed = urlsplit(artifact)
    sha = ARTIFACT.fullmatch(parsed.path)
    if parsed.scheme != 'https' or not dns(parsed.hostname) or parsed.username is not None or parsed.query or parsed.fragment or not sha:
        raise ValueError('A digest-pinned HTTPS Wasm artifact is required')
    host = settings['collectorServiceDns']
    if not dns(host) or not re.fullmatch(r'ai-platform-collector-durable\.[a-z0-9-]+\.svc\.[a-z0-9.-]+', host):
        raise ValueError('The dedicated strict writer Service DNS is required')
    cluster = f'outbound|{TLS_PORT}||{host}'
    routes = settings['routes']
    if type(routes) is not list or not 1 <= len(routes) <= 64:
        raise ValueError('One to 64 explicitly bound native routes are required')
    groups = {}
    seen = set()
    # Stock HTTP/AI/MCP Ingress-backed policies project matchRules.ingress
    # into _match_route_ without renaming. Other route families are not yet supported.
    for route in routes:
        if type(route) is not dict or set(route) != {'ingress', 'envoyRoute', 'interface_id', 'capability_id', 'revision_id', 'protocol'}:
            raise ValueError('Explicit Ingress, Envoy route and revision are required')
        ingress, name = route['ingress'], route['envoyRoute']
        if (not dns(ingress) or not isinstance(name, str) or not ROUTE.fullmatch(name) or name != ingress or name in seen
                or route['protocol'] not in ('HTTP', 'MODEL', 'MCP_STREAMABLE_HTTP')
                or any(not isinstance(route[k], str) or not ID.fullmatch(route[k]) for k in ('interface_id', 'capability_id', 'revision_id'))):
            raise ValueError('Invalid or duplicate route binding')
        seen.add(name)
        groups.setdefault(ingress, {})[name] = {k: v for k, v in route.items() if k not in ('ingress', 'envoyRoute')}

    def item(version, kind, name, spec):
        return {'apiVersion': version, 'kind': kind, 'metadata': {'name': name, 'namespace': ns,
                'labels': {'platform.ciic.com/managed-by': owner}}, 'spec': spec}

    gate = envoy_filter_spec(selector)
    tls = {'name': 'envoy.transport_sockets.tls', 'typed_config': {
        '@type': 'type.googleapis.com/envoy.extensions.transport_sockets.tls.v3.UpstreamTlsContext',
        'sni': host, 'common_tls_context': {'tls_certificates': [{
            'certificate_chain': {'filename': TLS_DIR + '/client.crt'}, 'private_key': {'filename': TLS_DIR + '/client.key'}}],
            'validation_context': {'trusted_ca': {'filename': TLS_DIR + '/ca.crt'}, 'match_typed_subject_alt_names': [
                {'san_type': 'DNS', 'matcher': {'exact': host}}]}}}}
    # The write cluster is supplied here, not registered as a normal application
    # service: if the resource is missing there is no similarly named cleartext
    # fallback. It is never a destination for a published product route.
    gate['configPatches'].append({'applyTo': 'CLUSTER', 'match': {'context': 'GATEWAY'}, 'patch': {
        'operation': 'ADD', 'value': {'name': cluster, 'type': 'STRICT_DNS', 'dns_lookup_family': 'V4_ONLY',
        'connect_timeout': '1s', 'transport_socket': tls, 'load_assignment': {'cluster_name': cluster, 'endpoints': [{
            'lb_endpoints': [{'endpoint': {'address': {'socket_address': {'address': host, 'port_value': TLS_PORT}}}}]}]}}}})
    items = [item('networking.istio.io/v1alpha3', 'EnvoyFilter', GATE_NAME, gate)]
    for idx, (ingress, bindings) in enumerate(sorted(groups.items())):
        config = {'durable_ack': True, 'four_views': True, 'request_context': True, 'mcp_session_link': True,
                  'native_routes': bindings, 'collector_cluster': cluster, 'collector_authority': host}
        for role, phase, priority in (('client', 'AUTHN', 2000), ('upstream', 'STATS', -100)):
            scoped = dict(config, **({'capture_role': 'upstream', 'accept_signed_scope': True} if role == 'upstream' else {}))
            items.append(item('extensions.higress.io/v1alpha1', 'WasmPlugin', f'platform-strict-capture-{idx}-{role}', {
                'url': artifact, 'sha256': sha[1], 'phase': phase, 'priority': priority, 'failStrategy': 'FAIL_CLOSE',
                'defaultConfigDisable': True, 'matchRules': [{'ingress': [ingress], 'configDisable': False, 'config': scoped}],
                'vmConfig': {'env': [{'name': 'PLATFORM_CAPTURE_KEY', 'valueFrom': 'HOST'}]}}))
    return {'apiVersion': 'v1', 'kind': 'List', 'items': items}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('settings', type=pathlib.Path)
    p.add_argument('--output', required=True, type=pathlib.Path)
    args = p.parse_args()
    try:
        rendered = bundle(json.loads(args.settings.read_text()))
        with args.output.open('x') as out:
            out.write(json.dumps(rendered, indent=2) + '\n')
    except (OSError, TypeError, ValueError):
        raise SystemExit('Offline capture candidate not rendered: invalid input or existing output') from None
    print('Offline candidate only; nothing was applied or exposed.')


if __name__ == '__main__':
    main()
