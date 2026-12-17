import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';

const source=await fs.readFile(new URL('../src/components/consumerLabels.ts',import.meta.url),'utf8');
const code=ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ES2022}}).outputText;
const {consumerLabel,consumerMatches}=await import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'));

test('application identity is labeled and searchable without changing the underlying credential',()=>{
  const row={consumerName:'platform-123456',applicationName:'人事应用'};
  assert.equal(consumerLabel(row,[row]),'应用：人事应用');
  assert.ok(consumerMatches(row,'人事'));
  assert.ok(consumerMatches(row,'PLATFORM-123'));
  assert.equal(row.consumerName,'platform-123456');
});
test('same named applications remain distinguishable and native names remain available',()=>{
  const a={consumerName:'platform-aaaaaa',applicationName:'同名应用'};
  const b={consumerName:'platform-bbbbbb',applicationName:'同名应用'};
  assert.notEqual(consumerLabel(a,[a,b]),consumerLabel(b,[a,b]));
  const c={consumerName:'platform-a123456',applicationName:'同名应用'};
  const d={consumerName:'platform-b123456',applicationName:'同名应用'};
  assert.notEqual(consumerLabel(c,[c,d]),consumerLabel(d,[c,d]));
  assert.equal(consumerLabel({consumerName:'legacy-user'},[]),'legacy-user');
  assert.equal(consumerMatches(a,'not-found'),false);
});
