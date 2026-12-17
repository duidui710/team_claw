// Proxy-Wasm ABI smoke test. Routing metadata is mocked here; real Envoy delivery is tested separately.
const assert = require('node:assert/strict');
const { WASI } = require('node:wasi');
const { readFileSync } = require('node:fs');

const artifact = new WebAssembly.Module(readFileSync(process.argv[2]));
assert.deepEqual(WebAssembly.Module.customSections(artifact, 'platform-capabilities')
  .map(section => Buffer.from(section).toString()), ['request-target-block-v1']);
const rule = {
  block_exact_urls: ['/fixture/blocked', '/fixture/query?x=1'],
  blocked_code: 451, blocked_message: 'fixture blocked', case_sensitive: true,
};
const exact = { status: 451, body: 'fixture blocked', detail: 'platform.request_target_block.exact' };
const cases = [
  ['/fixture/blocked', exact], ['/fixture/blocked-extra', null], ['/fixture/blocked?x=1', null],
  ['/fixture/BLOCKED', null], ['/fixture/query', null], ['/fixture/query?x=1', exact],
  ['/fixture/query?x=1&extra=1', null],
];
function verify(ruleConfig, requests, shouldLoad = true) {
  const configuration = Buffer.from(JSON.stringify(ruleConfig));
  const wasi = new WASI({ version: 'preview1' });
  let instance, headers, route, response;
  const warnings = [];
  const host = Object.fromEntries(WebAssembly.Module.imports(artifact)
    .filter(x => x.module === 'env').map(x => [x.name, () => 1]));
  const bytes = (ptr, len) => Buffer.from(instance.exports.memory.buffer, ptr, len);
  function output(data, ptrOut, sizeOut) {
    const ptr = instance.exports.proxy_on_memory_allocate(data.length);
    bytes(ptr, data.length).set(data);
    const view = new DataView(instance.exports.memory.buffer);
    view.setUint32(ptrOut, ptr, true);
    view.setUint32(sizeOut, data.length, true);
    return 0;
  }
  function pairs() {
    const rows = Object.entries(headers).map(row => row.map(value => Buffer.from(value)));
    const sizes = Buffer.alloc(4 + 8 * rows.length);
    sizes.writeUInt32LE(rows.length);
    rows.forEach(([k, v], i) => {
      sizes.writeUInt32LE(k.length, 4 + 8 * i);
      sizes.writeUInt32LE(v.length, 8 + 8 * i);
    });
    const separator = Buffer.alloc(1);
    return Buffer.concat([sizes, ...rows.flatMap(([k, v]) => [k, separator, v, separator])]);
  }
  Object.assign(host, {
    proxy_log: (level, ptr, len) => { if (level >= 3) warnings.push(bytes(ptr, len).toString()); return 0; },
    proxy_get_buffer_bytes: (type, _start, _max, ptr, len) => type === 7 ? output(configuration, ptr, len) : 1,
    proxy_get_header_map_value: (_type, kp, kl, ptr, len) => {
      const value = headers?.[bytes(kp, kl).toString()];
      return value === undefined ? 1 : output(Buffer.from(value), ptr, len);
    },
    proxy_get_header_map_pairs: (type, ptr, len) => type === 0 ? output(pairs(), ptr, len) : 1,
    proxy_get_property: (kp, kl, ptr, len) => {
      const key = bytes(kp, kl).toString();
      const value = key === 'route_name' ? route : key === 'plugin_name' ? 'platform-request-target-block' : undefined;
      return value === undefined ? 1 : output(Buffer.from(value), ptr, len);
    },
    proxy_set_property: () => 0,
    proxy_remove_header_map_value: () => 0,
    proxy_send_local_response: (status, dp, dl, bp, bl) => {
      response = { status, body: bytes(bp, bl).toString(), detail: bytes(dp, dl).toString() };
      return 0;
    },
  });
  instance = new WebAssembly.Instance(artifact, { wasi_snapshot_preview1: wasi.wasiImport, env: host });
  wasi.initialize(instance);
  const wasm = instance.exports;
  wasm.proxy_on_context_create(1, 0);
  assert.equal(wasm.proxy_on_vm_start(1, 0), 1);
  const loaded = wasm.proxy_on_configure(1, configuration.length);
  assert.equal(loaded, Number(shouldLoad), `configure: ${warnings.join(' | ')}`);
  for (const [i, [path, expected, routeName = 'fixture-route'] ] of requests.entries()) {
    route = routeName;
    headers = { ':path': path, ':method': 'GET', ':authority': 'fixture.invalid', ':scheme': 'https' };
    response = null;
    wasm.proxy_on_context_create(i + 2, 1);
    wasm.proxy_on_request_headers(i + 2, Object.keys(headers).length, 1);
    assert.deepEqual(response, expected, `${route}: ${path}; ${warnings.join(' | ')}`);
    wasm.proxy_on_delete(i + 2);
  }
}
verify(rule, cases);
const scoped = { _rules_: [{ _match_route_: ['fixture-route'], ...rule }] };
verify(scoped, [...cases, ['/fixture/blocked', null, 'unrelated-route'], ['/fixture/blocked', null, 'fixture-route-sibling']]);
verify({ _rules_: [{ _match_route_: ['fixture-route'], ...rule, block_urls: ['/other'] }] }, [], false);
verify({ ...rule, case_sensitive: false }, [['/FIXTURE/BLOCKED', exact]]);
console.log('PASS standalone and route-scoped exact request-target WASM ABI (17 requests, invalid rule rejected)');
