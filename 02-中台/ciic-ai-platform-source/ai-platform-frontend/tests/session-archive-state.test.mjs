import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import test from 'node:test';
import ts from 'typescript';

const source = await fs.readFile(new URL('../src/sessionArchiveState.ts', import.meta.url), 'utf8');
const js = ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2022 } }).outputText;
const { archiveWaitUntil, missingArchiveNote } = await import('data:text/javascript;base64,' + Buffer.from(js).toString('base64'));
const trial = {
  source: 'TRIAL', status: 'SUCCEEDED', captureState: 'MISSING', archivePending: false,
  startedAt: '2026-12-14T07:30:35.114Z', finishedAt: '2026-12-14T07:30:47.043Z',
};
const end = Date.parse(trial.finishedAt);

test('finished trials opened from the records list wait for delayed collection, without restarting the deadline on every poll', () => {
  assert.equal(archiveWaitUntil(trial, 0), end + 120_000);
  assert.equal(archiveWaitUntil(trial, end + 45_000), end + 120_000);
  assert.equal(missingArchiveNote(trial, true), '本轮内容正在归档。');
  assert.match(missingArchiveNote(trial, false), /暂未读到.*刷新/);
});

test('receipts still wait for pending formal calls, without polling terminal archive states', () => {
  const receipt = end + 45_000;
  assert.equal(archiveWaitUntil({ ...trial, source: 'FORMAL', captureState: 'PARTIAL', archivePending: true }, receipt), receipt);
  assert.equal(archiveWaitUntil({ ...trial, captureState: 'PARTIAL', archivePending: false }, receipt), 0);
  for (const captureState of ['COMPLETE', 'EXPIRED', 'NOT_REQUESTED']) {
    assert.equal(archiveWaitUntil({ ...trial, captureState }, receipt), 0);
  }
  assert.match(missingArchiveNote({ ...trial, captureState: 'PARTIAL' }, false), /未完整归档/);
});
