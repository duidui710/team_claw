import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';

const source = await fs.readFile(new URL('../src/service-key.ts', import.meta.url), 'utf8');
const compiled = ts.transpileModule(source, {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 },
}).outputText;
const { serviceKeyCredential } = await import('data:text/javascript;base64,' + Buffer.from(compiled).toString('base64'));

test('typing a Key or pasting its Bearer header produces the same credential', () => {
  for (const input of ['demo-token', ' Bearer demo-token\n', 'bearer\tdemo-token']) {
    assert.equal(serviceKeyCredential(input), 'Bearer demo-token');
  }
  assert.equal(serviceKeyCredential('  '), null);
});

test('an incomplete scheme, extra header text or oversized Key is rejected', () => {
  for (const input of ['Bearer', 'Bearer demo-token\r\nHeader: value', 'a'.repeat(257)]) {
    assert.throws(() => serviceKeyCredential(input), /有效联调 Key/);
  }
});
