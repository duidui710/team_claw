"""Build the native Envoy guard for a dedicated strict-capture gateway workload.

No application header is trusted. The policy is independent of either recorder
WasmPlugin and applies to every route reaching this router, including an
unexpected new or renamed route. Do not use on a shared/mixed-mode workload.
"""

FILTER = 'envoy.filters.http.rbac'
GATE_NAME = 'platform-durable-capture-before-router'
STATE_KEY = 'wasm.platform_capture_upstream_commit_v1'
ORDER = 10000  # After native HTTP filter insertions; verify each effective HCM.


def http_filter():
    return {'name': FILTER, 'typed_config': {
        '@type': 'type.googleapis.com/envoy.extensions.filters.http.rbac.v3.RBAC',
        'rules': {'action': 'ALLOW', 'policies': {'committed_capture': {
            'permissions': [{'any': True}],
            'principals': [{'filter_state': {'key': STATE_KEY, 'string_match': {'exact': 'committed'}}}]
        }}}
    }}


def envoy_filter_spec(selector):
    if not selector or type(selector) is not dict or not all(type(k) is str and k and type(v) is str and v for k, v in selector.items()):
        raise ValueError('Exact dedicated gateway workload labels are required')
    return {'workloadSelector': {'labels': dict(selector)}, 'priority': ORDER, 'configPatches': [{
        'applyTo': 'HTTP_FILTER',
        'match': {'context': 'GATEWAY', 'listener': {'filterChain': {'filter': {
            'name': 'envoy.filters.network.http_connection_manager',
            'subFilter': {'name': 'envoy.filters.http.router'}
        }}}},
        'patch': {'operation': 'INSERT_BEFORE', 'value': http_filter()}
    }]}
