import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';

const source = await fs.readFile(new URL('../src/mcpSseCursor.ts', import.meta.url), 'utf8');
const code = ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2022 } }).outputText;
const { mcpSseCursor } = await import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'));

test('only a complete SSE event advances the resume cursor', () => {
  const ids = [];
  const read = mcpSseCursor(id => ids.push(id));
  ['id: ex', 'ample\r', '\ndata: first\r\n', '\r'].forEach(read);
  assert.deepEqual(ids, ['example']);
  read('\nid: truncated\ndata: next');
  assert.deepEqual(ids, ['example']);
  read('\n\n');
  assert.deepEqual(ids, ['example', 'truncated']);
});

test('empty and unsupported event IDs clear the resumable value', () => {
  const ids = [];
  const read = mcpSseCursor(id => ids.push(id));
  read('id: event-1\ndata: first\n\nid:\ndata: second\n\nid: '+ 'x'.repeat(129) + '\ndata: third\n\n');
  assert.deepEqual(ids, ['event-1', '', '']);
});
