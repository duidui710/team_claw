import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';

const source=await readFile(new URL('../src/components/NativeAiRouteLookup.vue',import.meta.url),'utf8');
const {descriptor}=parse(source);
const script=compileScript(descriptor,{id:'ai-route-lookup'}).content;
const code=ts.transpileModule(script,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText;
function fixture(){
  const calls=[], exports={};
  const api=(path,{signal})=>new Promise((resolve,reject)=>calls.push({path,signal,resolve,reject}));
  new Function('require','exports',code)(name=>name==='vue'?vue:{api,nativeErrorMessage:error=>error.message},exports);
  let state;
  const component=exports.default, setup=component.setup;
  component.setup=(props,context)=>(state=setup(props,context));
  component.render=()=>vue.h('details');
  const app=vue.createRenderer({createElement:()=>({}),insert(){},remove(){},patchProp(){},
    createText:()=>({}),createComment:()=>({}),setText(){},setElementText(){},parentNode:()=>null,nextSibling:()=>null}).createApp(component);
  app.mount({});
  return {state,calls,unmount:()=>app.unmount()};
}

test('the native AI lookup reads only the named resource and displays the separate original identities',async()=>{
  const f=fixture();f.state.name.value=' chat ';
  const request=f.state.load();
  assert.equal(f.calls[0].path,'/platform/gateway/directory/routes/ai-preview?name=chat');
  const data={name:'chat',declaration:{name:'ai-route-chat',uid:'declaration-uid'},primary:{identity:{name:'ai-route-chat.internal',uid:'primary-uid'}},readOnly:true};
  f.calls[0].resolve(data);await request;
  assert.deepEqual(f.state.preview.value,data);
  const template=descriptor.template.content;
  assert.match(template,/preview\.declaration\.name/);
  assert.match(template,/route\.identity\.name/);
  assert.doesNotMatch(template,/RouterLink|capabilityId|发布草稿/);
  assert.match(template,/<details>\s*<summary>展开原生资源标识（排查用）<\/summary>[\s\S]*?UID \{\{id.uid\}\}/);
  assert.equal(f.state.matchLabel('Exact'),'精确匹配');
  assert.equal(f.state.matchLabel('Prefix'),'前缀匹配');
  assert.equal(f.state.matchLabel('ImplementationSpecific'),'按网关规则匹配');
  assert.equal(f.state.matchLabel(''),'未声明匹配方式');
  assert.equal(f.state.matchLabel('custom'),'custom');
  f.unmount();
});

test('changing the original name aborts the old lookup, and refusing access does not show stale data',async()=>{
  const f=fixture();f.state.name.value='previous';
  const old=f.state.load();f.state.name.value='current';
  assert.equal(f.calls[0].signal.aborted,true);
  const now=f.state.load();f.calls[0].resolve({name:'previous'});await old;
  assert.equal(f.state.preview.value,undefined);
  f.calls[1].reject(new Error('网关读取权限或连接不可用'));await now;
  assert.equal(f.state.failure.value,'网关读取权限或连接不可用');
  assert.equal(f.state.preview.value,undefined);f.unmount();
});
