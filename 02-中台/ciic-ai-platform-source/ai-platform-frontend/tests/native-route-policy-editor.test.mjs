import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import { createRequire } from 'node:module';
import ts from 'typescript';
import * as vue from 'vue';
import { compileTemplate, parse } from 'vue/compiler-sfc';
import { renderToString } from 'vue/server-renderer';

const source = await fs.readFile(new URL('../src/nativeRoutePolicyEditor.ts', import.meta.url), 'utf8');
const code = ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS } }).outputText;
const first = { editable: true, editableConfiguration: { enabled: false, settings: {} }, configurationVersion: 'before',
  nativeResource: { kind: 'WasmPlugin', name: 'cors-2.0.4', namespace: 'isolated', scope: '路由：fixture', installed: false } };
const { installed, ...location } = first.nativeResource;
const applied = { ...first, configurationVersion: 'applied', nativeResource: location,
  editableConfiguration: { enabled: true, settings: { allow_origins: ['https://market.example'] } } };

test('the resource display shows a readable link to the actual plugin and never invents it for the fallback connection', async () => {
  const filename = 'NativePolicyLocation.vue';
  const file = await fs.readFile(new URL('../src/components/' + filename, import.meta.url), 'utf8');
  const { descriptor } = parse(file, { filename });
  const template = compileTemplate({ source: descriptor.template.content, id: 'fixture', filename, ssr: true, ssrCssVars: [] });
  assert.deepEqual(template.errors, []);
  const renderedCode = ts.transpileModule(template.code, { compilerOptions: { module: ts.ModuleKind.CommonJS } }).outputText;
  const exports = {};
  new Function('require', 'exports', renderedCode)(createRequire(import.meta.url), exports);
  const component = { props: ['resource'], ssrRender: exports.ssrRender };
  const render = resource => renderToString(vue.createSSRApp(component, { resource }));
  const planned = await render(first.nativeResource);
  assert.match(planned, /<summary>对应的 Higress 插件：<code>cors-2\.0\.4<\/code> · 尚未安装<\/summary>/);
  assert.match(planned, /命名空间<\/dt><dd><code>isolated/);
  assert.match(planned, /影响范围<\/dt><dd>路由：fixture/);
  assert.match(planned, /资源类型<\/dt><dd><code>WasmPlugin/);
  assert.match(await render(location), /· 已安装/);
  assert.match(await render(undefined), /当前连接未返回对应的 Higress 插件位置/);
});

function fixture() {
  const requests = [], notifications = [], populated = [];
  const f = { target: 'fixture', response: first, operation: 'SUCCEEDED' };
  const mocks = {
    query: p => new URLSearchParams(p).toString(), errorMessage: e => e.message,
    api: async path => {
      requests.push(['GET', path]);
      if (f.response instanceof Error) throw f.response;
      return f.response;
    },
    command: async (path, body, version, method) => {
      requests.push([method, path, body, version]);
      return { state: f.operation };
    },
  };
  const exports = {};
  new Function('require', 'exports', code)(name => name === 'vue' ? vue : mocks, exports);
  const state = exports.useNativeRoutePolicyEditor('cors', () => f.target, v => populated.push(v), () => notifications.push('saved'));
  return { f, state, requests, notifications, populated };
}

test('first installation reads back the gateway settings and native identity using the original version for the write', async () => {
  const { f, state, requests, notifications, populated } = fixture();
  await state.open();
  assert.equal(state.view.value.nativeResource.installed, false);
  f.response = applied;
  const config = { enabled: true, origins: ['https://market.example'] };
  await state.save(() => config);
  assert.deepEqual(requests.map(r => r[0]), ['GET', 'PUT', 'GET']);
  assert.deepEqual(requests[1], ['PUT', '/platform/gateway/configurations/business/cors?target=fixture', { configuration: config }, 'before']);
  assert.deepEqual(state.view.value.nativeResource, location);
  assert.deepEqual(populated.at(-1), applied.editableConfiguration);
  assert.equal(state.saved.value, true);
  assert.deepEqual(notifications, ['saved']);
});

test('a saved write with failed readback does not display stale settings or allow a duplicate submission', async () => {
  const { f, state, requests, notifications } = fixture();
  await state.open();
  f.response = new Error('transport failed');
  await state.save(() => ({ enabled: true }));
  await state.save(() => ({ enabled: true }));
  assert.equal(state.saved.value, true);
  assert.equal(state.view.value, undefined);
  assert.match(state.error.value, /已保存.*未能读取/);
  assert.equal(requests.filter(r => r[0] === 'PUT').length, 1);
  assert.deepEqual(notifications, ['saved']);
});

test('switching routes reloads instead of submitting fields from the previous route', async () => {
  const { f, state, requests } = fixture();
  await state.open();
  f.target = 'another-route';
  f.response = { ...first, nativeResource: { ...first.nativeResource, scope: '路由：another-route' } };
  await state.save(() => ({ enabled: true }));
  assert.deepEqual(requests.map(r => r[0]), ['GET', 'GET']);
  assert.match(requests[1][1], /target=another-route$/);
  assert.equal(state.view.value.nativeResource.scope, '路由：another-route');
});

test('a nonterminal save does not claim success or perform confirmed-value readback', async () => {
  const { f, state, requests, notifications } = fixture();
  await state.open();
  f.operation = 'RUNNING';
  await state.save(() => ({ enabled: true }));
  assert.equal(state.saved.value, false);
  assert.match(state.error.value, /尚未确认/);
  assert.deepEqual(requests.map(r => r[0]), ['GET', 'PUT']);
  assert.deepEqual(notifications, []);
});
