import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';
import {parse} from '@vue/compiler-sfc';
const source=await fs.readFile(new URL('../src/components/GatewayBusinessRouteEditor.vue',import.meta.url),'utf8');
const {descriptor}=parse(source);
const code=ts.transpileModule(descriptor.script.content,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ES2022}}).outputText;
const {routeModelValue,updateRouteModel,renameRouteModels}=await import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'));

test('the form reads the selected model mapping rather than the first unrelated entry',()=>{
 const original={provider:'maas',modelMapping:{other:'other-upstream',public:'actual-upstream'},weight:100};
 assert.equal(routeModelValue(original,'public'),'actual-upstream');
 const changed=updateRouteModel(original,'public','updated-upstream');
 assert.equal(routeModelValue(changed,'public'),'updated-upstream');
 assert.deepEqual(changed.modelMapping,{other:'other-upstream',public:'updated-upstream'});
 assert.equal(original.modelMapping.public,'actual-upstream');
 assert.equal(routeModelValue(original,'missing'),'');
 assert.equal(routeModelValue({modelMapping:{'*':'wildcard-upstream'}},'public'),'wildcard-upstream');
});

test('changing the public and upstream model together keeps the entered upstream value in every deployment',()=>{
 const original=[{provider:'a',weight:40,modelMapping:{other:'unrelated',old:'upstream-a'}},{provider:'b',weight:60,modelMapping:{old:'upstream-b'}}];
 const edited=original.map((row,i)=>updateRouteModel(row,'old','new-upstream-'+i));
 const saved=renameRouteModels(edited,'old','new');
 assert.deepEqual(saved.map(row=>row.modelMapping.new),['new-upstream-0','new-upstream-1']);
 assert.equal(saved[0].modelMapping.other,'unrelated');
 assert.ok(saved.every(row=>!Object.hasOwn(row.modelMapping,'old')));
 assert.deepEqual(saved.map(row=>row.weight),[40,60]);
 assert.equal(original[0].modelMapping.old,'upstream-a');
 assert.deepEqual(renameRouteModels(saved,'new','new'),saved);
});

test('a rename cannot overwrite another existing mapping or partially mutate the current form',()=>{
 const rows=[{modelMapping:{old:'a'}},{modelMapping:{old:'b',new:'preserve'}}];
 const before=JSON.stringify(rows);
 assert.throws(()=>renameRouteModels(rows,'old','new'),/已存在映射/);
 assert.equal(JSON.stringify(rows),before);
});
