import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';

const source = await fs.readFile(new URL('../src/callCost.ts', import.meta.url), 'utf8');
const code = ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 } }).outputText;
const { missingCallCostLabel } = await import(`data:text/javascript;base64,${Buffer.from(code).toString('base64')}`);
const completed = { capabilityType: 'HTTP', finishedAt: '2026-12-10T11:00:00Z' };

test('only a known completed non-model call without reported usage is shown without model cost', () => {
  assert.equal(missingCallCostLabel(completed), '无模型费用');
  assert.equal(missingCallCostLabel({ ...completed, source: 'TRIAL' }), '无模型费用');
  for (const patch of [{ finishedAt: null }, { finishedAt: 'unknown' }, { capabilityType: undefined }, { capabilityType: 'MODEL' }, { usage: { state: 'PENDING_USAGE' } }]) {
    assert.equal(missingCallCostLabel({ ...completed, ...patch }), '等待核算');
  }
  assert.equal(missingCallCostLabel({ ...completed, capabilityType: 'MODEL', source: 'TRIAL' }), '等待估算');
});
