import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';

const source = await readFile(new URL('../src/components/GatewayPublicationLookup.vue', import.meta.url), 'utf8');
const script = compileScript(parse(source).descriptor, { id: 'lookup' }).content;
const code = ts.transpileModule(script, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 } }).outputText;

function fixture() {
  const calls = [], exports = {};
  class ApiError extends Error { constructor(code, message) { super(message); this.code=code; } }
  const api = (path, { signal }) => new Promise((resolve, reject) => calls.push({ path, signal, resolve, reject }));
  new Function('require', 'exports', code)(name => name === 'vue' ? vue : { api, ApiError, nativeErrorMessage: String }, exports);
  const component = exports.default;
  let state, panel;
  component.render = function render() { return vue.h('details', { ref: 'panel' }); };
  const setup = component.setup;
  component.setup = (props, context) => (state = setup(props, context));
  const { createApp } = vue.createRenderer({
    createElement: () => (panel = { querySelector: () => null }), insert() {}, remove() {}, patchProp() {},
    createText: () => ({}), createComment: () => ({}), setText() {}, setElementText() {},
    parentNode: () => null, nextSibling: () => null,
  });
  const selection = vue.ref();
  const app = createApp({ render: () => vue.h(component, { ingress: selection.value }) });
  app.mount({});
  return { ApiError, select: name => (selection.value = { name }), calls, state, panel, unmount: () => app.unmount() };
}

test('the row action opens a read-only live lookup; a late result for another route is discarded', async () => {
  const f = fixture();
  f.select('first');
  await vue.nextTick();
  assert.equal(f.panel.open, true);
  assert.equal(f.calls[0].path, '/platform/gateway/publication-reference?kind=Ingress&name=first');
  f.select('second');
  await vue.nextTick();
  assert.equal(f.calls[0].signal.aborted, true);
  assert.equal(f.calls[1].path, '/platform/gateway/publication-reference?kind=Ingress&name=second');
  f.calls[0].resolve({ state: 'IN_SYNC', capabilityName: 'Old record' });
  await vue.nextTick();
  assert.equal(f.state.result.value, undefined);
  assert.equal(f.state.busy.value, true);
  f.calls[1].resolve({ state: 'REPLACED', name: 'second' });
  await vue.nextTick();
  assert.equal(f.state.result.value.state, 'REPLACED');
  assert.equal(f.state.result.value.capabilityName, undefined);
  f.unmount();
});

test('moving from a shared plugin to a row does not reuse the old plugin scope', async () => {
  const f = fixture();
  f.state.kind.value = 'WasmPlugin';
  f.state.name.value = 'key-auth.internal';
  const plugin = f.state.lookup();
  f.calls[0].resolve({ scope: 'INGRESS_RULES', state: 'SCOPE_REQUIRED' });
  await plugin;
  f.state.routeName.value = 'old-scope';
  void f.state.lookup();
  assert.match(f.calls[1].path, /&routeName=old-scope$/);
  f.select('http-route');
  await vue.nextTick();
  assert.equal(f.calls[1].signal.aborted, true);
  assert.equal(f.calls[2].path, '/platform/gateway/publication-reference?kind=Ingress&name=http-route');
  f.unmount();
  assert.equal(f.calls[2].signal.aborted, true);
});

test('native preview is a distinct name-only request and does not establish market ownership', async () => {
  const f = fixture();
  f.state.name.value = ' native-route.example ';
  const request = f.state.previewNativeIngress();
  assert.equal(f.calls[0].path, '/platform/gateway/directory/routes/ingress-preview?name=native-route.example');
  const preview = { identity: { name: 'native-route.example', uid: 'uid-1', resourceVersion: '16' }, readOnly: true };
  f.calls[0].resolve(preview);
  await request;
  assert.deepEqual(f.state.ingressPreview.value, preview);
  assert.equal(f.state.result.value, undefined);
  assert.equal(f.state.busy.value, false);
  f.unmount();
});

test('native preview discards an old response after selection changes and surfaces current errors', async () => {
  const f = fixture();
  f.state.name.value = 'old-route';
  const old = f.state.previewNativeIngress();
  f.state.name.value = 'current-route';
  assert.equal(f.calls[0].signal.aborted, true);
  const current = f.state.previewNativeIngress();
  f.calls[0].resolve({ identity: { name: 'old-route' } });
  await old;
  assert.equal(f.state.ingressPreview.value, undefined);
  assert.equal(f.state.busy.value, true);
  f.calls[1].reject(new Error('网关路由已不存在，请刷新核对'));
  await current;
  assert.match(f.state.failure.value, /网关路由已不存在/);
  assert.equal(f.state.ingressPreview.value, undefined);
  assert.equal(f.state.busy.value, false);
  f.state.kind.value = 'WasmPlugin';
  await f.state.previewNativeIngress();
  assert.equal(f.calls.length, 2);
  f.unmount();
});

test('native preview panel is not gated on the combined inventory request', async () => {
  const page = await readFile(new URL('../src/views/GatewayAdministration.vue', import.meta.url), 'utf8');
  const template = parse(page).descriptor.template.content;
  const panel = template.indexOf('<GatewayPublicationLookup');
  const gate = template.indexOf('<RemoteState');
  assert.ok(panel >= 0 && gate > panel);
});

test('finds a plain Ingress by path independently, then verifies the same UID and version before displaying it', async () => {
  const f = fixture();
  f.state.searchTerm.value = '/models?literal=name';
  const search = f.state.searchIngress();
  assert.equal(f.calls[0].path, '/platform/gateway/directory/routes/ingress-search?q=%2Fmodels%3Fliteral%3Dname');
  const identity = {name:'human-route',uid:'uid-8',resourceVersion:'909'};
  f.calls[0].resolve({items:[{identity,paths:[]}],matched:1});
  await search;
  f.state.openNativeResult(f.state.searchResult.value.items[0].identity);
  assert.equal(f.calls[1].path, '/platform/gateway/directory/routes/ingress-preview?name=human-route&uid=uid-8&resourceVersion=909');
  f.calls[1].reject(new Error('路由在查找后已修改'));
  await vue.nextTick();
  assert.match(f.state.failure.value, /查找后已修改/);
  assert.equal(f.state.ingressPreview.value, undefined);
  assert.equal(f.state.result.value, undefined);
  f.state.name.value = 'other-route';
  void f.state.previewNativeIngress();
  assert.equal(f.calls[2].path, '/platform/gateway/directory/routes/ingress-preview?name=other-route');
  f.unmount();
});

test('a late route search never repopulates results for a new input', async () => {
  const f = fixture();
  const old = f.state.searchIngress();
  f.state.searchTerm.value = '/new';
  assert.equal(f.calls[0].signal.aborted, true);
  const current = f.state.searchIngress();
  f.calls[0].resolve({items:[{name:'old'}],matched:1});
  await old;
  assert.equal(f.state.searchResult.value, undefined);
  f.calls[1].resolve({items:[],matched:0});
  await current;
  assert.equal(f.state.searchResult.value.matched, 0);
  f.unmount();
});

test('HTTPS inspection is tied to the selected native version and does not change the base preview', async () => {
  const f = fixture();
  f.state.name.value = 'http-route';
  const previewRequest = f.state.previewNativeIngress();
  const identity = {kind:'Ingress',name:'http-route',uid:'route-uid',resourceVersion:'17',gateway:'isolated',namespace:'higress'};
  const preview = {identity,readOnly:true};
  f.calls[0].resolve(preview);
  await previewRequest;
  const inspection = f.state.checkDomains();
  assert.equal(f.calls[1].path, '/platform/gateway/directory/routes/ingress-domains?name=http-route&uid=route-uid&resourceVersion=17');
  const domains = [{host:'orders.example',enableHttps:'force',certificateReference:'native-cert'}];
  f.calls[1].resolve({identity,domains});
  await inspection;
  assert.deepEqual(f.state.domainBindings.value, domains);
  assert.deepEqual(f.state.ingressPreview.value, preview);
  assert.equal(f.state.result.value, undefined);
  const retry = f.state.checkDomains();
  f.calls[2].reject(new f.ApiError('GATEWAY_INVENTORY_UNAVAILABLE','read denied'));
  await retry;
  assert.match(f.state.domainError.value, /读取权限/);
  assert.equal(f.state.domainBindings.value, undefined);
  assert.deepEqual(f.state.ingressPreview.value, preview);
  const wrong = f.state.checkDomains();
  f.calls[3].resolve({identity:{...identity,uid:'same-name-replacement'},domains});
  await wrong;
  assert.match(f.state.domainError.value, /不是当前选定/);
  const pending = f.state.checkDomains();
  f.state.name.value='new-route';
  assert.equal(f.calls[4].signal.aborted,true);
  f.calls[4].resolve({identity,domains});
  await pending;
  assert.equal(f.state.domainBindings.value, undefined);
  assert.equal(f.state.domainError.value, '');
  f.unmount();
});

test('plugin and upstream inspections are independent and never establish ownership', async () => {
  const f = fixture();
  const identity = {kind:'Ingress',name:'native-orders',uid:'route-uid',resourceVersion:'17',gateway:'isolated',namespace:'higress'};
  f.state.name.value = identity.name;
  const preview = f.state.previewNativeIngress();
  f.calls[0].resolve({identity,readOnly:true});
  await preview;
  const plugins = f.state.checkDependency('plugins');
  const upstream = f.state.checkDependency('upstream');
  const params = '?name=native-orders&uid=route-uid&resourceVersion=17';
  assert.equal(f.calls[1].path, '/platform/gateway/directory/routes/ingress-plugins'+params);
  assert.equal(f.calls[2].path, '/platform/gateway/directory/routes/ingress-upstream'+params);
  f.calls[1].resolve({identity,readOnly:true,plugins:[{name:'key-auth.internal'}]});
  f.calls[2].reject(new f.ApiError('GATEWAY_INVENTORY_UNAVAILABLE','read denied'));
  await Promise.all([plugins,upstream]);
  assert.equal(f.state.dependency.plugins.data[0].name,'key-auth.internal');
  assert.match(f.state.dependency.upstream.error,/机器身份/);
  assert.equal(f.state.dependency.upstream.data,undefined);
  assert.equal(f.state.result.value,undefined);
  const retry = f.state.checkDependency('plugins');
  assert.equal(f.state.dependency.plugins.data,undefined);
  f.calls[3].resolve({identity:{...identity,uid:'same-name-replacement'},readOnly:true,plugins:[]});
  await retry;
  assert.match(f.state.dependency.plugins.error,/不是当前选定/);
  assert.equal(f.state.dependency.plugins.data,undefined);
  f.unmount();
});

test('changing the route discards stale dependency reads even if a response arrives later', async () => {
  const f = fixture();
  const identity = {kind:'Ingress',name:'native-orders',uid:'route-uid',resourceVersion:'17',gateway:'isolated',namespace:'higress'};
  f.state.name.value = identity.name;
  const preview = f.state.previewNativeIngress();
  f.calls[0].resolve({identity,readOnly:true});
  await preview;
  const upstream = f.state.checkDependency('upstream');
  f.state.name.value = 'new-route';
  assert.equal(f.calls[1].signal.aborted,true);
  f.calls[1].resolve({identity,readOnly:true,source:{name:'old-source'},destination:'old-source.dns:80',registrations:[]});
  await upstream;
  assert.equal(f.state.dependency.upstream.data,undefined);
  assert.equal(f.state.dependency.upstream.error,'');
  f.unmount();
});
