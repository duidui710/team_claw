import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';

const source = await fs.readFile(new URL('../src/modelTrialReply.ts', import.meta.url), 'utf8');
const timing = await fs.readFile(new URL('../src/callPerformance.ts', import.meta.url), 'utf8');
const options = { compilerOptions: { target: ts.ScriptTarget.ES2022 } };
const timingUrl = 'data:text/javascript;base64,' + Buffer.from(ts.transpileModule(timing, options).outputText).toString('base64');
const { recordedTiming, postFirstTokenRate } = await import(timingUrl);
const code = ts.transpileModule(source, options).outputText.replace(/['"]\.\/callPerformance['"]/, JSON.stringify(timingUrl));
const { readModelTrialReply } = await import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'));

test('reads actual answer chunks before the stream ends and handles split UTF-8 and CRLF', async () => {
  let feed;
  let thinking = '';
  let usage;
  let answer = '';
  let firstAnswer;
  const first = new Promise(resolve => { firstAnswer = resolve; });
  const incoming = new ReadableStream({ start(controller) { feed = controller; } });
  const completed = readModelTrialReply(new Response(incoming, { headers: { 'Content-Type': 'text/event-stream; charset=utf-8' } }),
    text => { answer += text; firstAnswer(); }, text => { thinking += text; }, value => { usage = value; });
  const initial = new TextEncoder().encode(
    'data: {"choices":[{"delta":{"reasoning_content":"思考"}}]}\r\n\r\n' +
    'data: {"choices":[{"delta":{"content":"你好"}}]}\r\n\r\n',
  );
  for (const byte of initial) feed.enqueue(Uint8Array.of(byte));
  await first;
  assert.equal(answer, '你好');
  assert.equal(thinking, '思考');
  feed.enqueue(new TextEncoder().encode('data: {"choices":[{"delta":{"content":"！"},"finish_reason":"stop"}]}\n\ndata: {"usage":{"prompt_tokens":12,"completion_tokens":8,"total_tokens":20},"choices":[]}\n\ndata: [DONE]\n\n'));
  feed.close();
  await completed;
  assert.equal(answer, '你好！');
  assert.deepEqual(usage, { inputTokens: 12, outputTokens: 8, totalTokens: 20 });
});

test('post-first speed uses the output span and does not use total duration or first SSE bytes', () => {
  const usage = { state: 'MEASURED', inputTokens: 12, outputTokens: 8, totalTokens: 20 };
  const measured = { durationMs: 650, firstBodyMs: 20, firstOutputMs: 100, outputSpanMs: 350 };
  assert.equal(postFirstTokenRate(recordedTiming(measured, usage)), 20);
  assert.equal(postFirstTokenRate(recordedTiming({ durationMs: 400, firstBodyMs: 20 }, usage)), undefined);
  assert.equal(postFirstTokenRate(recordedTiming({ ...measured, outputSpanMs: 0 }, usage)), undefined);
  assert.equal(postFirstTokenRate(recordedTiming({ ...measured, outputSpanMs: 551 }, usage)), undefined);
  assert.equal(postFirstTokenRate(recordedTiming(measured, { ...usage, outputTokens: 1, totalTokens: 13 })), undefined);
  assert.equal(postFirstTokenRate(recordedTiming(measured, { ...usage, state: 'MODEL_NOT_CALLED' })), undefined);
  assert.equal(recordedTiming({ durationMs: 100, firstBodyMs: 101 }, usage).firstBodyMs, undefined);
});

test('observes only generated SSE deltas and assigns coalesced events the same arrival time', async () => {
  const samples = [];
  const content = 'data: {"choices":[{"delta":{"role":"assistant"}}]}\n\n'
    + ': heartbeat\n\n'
    + 'data: {"choices":[{"delta":{"reasoning_content":"think"}}]}\n\n'
    + 'data: {"choices":[{"delta":{"content":"answer"}}]}\n\n'
    + 'data: {"choices":[{"delta":{},"finish_reason":"stop"}]}\n\n'
    + 'data: {"usage":{"prompt_tokens":6,"completion_tokens":4,"total_tokens":10}}\n\n'
    + 'data: [DONE]\n\n';
  await readModelTrialReply(new Response(content, { headers: { 'Content-Type': 'text/event-stream' } }),
    () => {}, () => {}, undefined, time => samples.push(time));
  assert.equal(samples.length, 2);
  assert.equal(samples[0], samples[1]);
});

test('honors a complete JSON response and retains partial text on abnormal stream EOF', async () => {
  let answer = '';
  const append = text => { answer += text; };
  await readModelTrialReply(Response.json({ choices: [{ message: { content: '完整回复' } }] }), append, () => {});
  assert.equal(answer, '完整回复');
  const partial = 'data: {"choices":[{"delta":{"content":"已收到"}}]}\n\n';
  await assert.rejects(readModelTrialReply(new Response(partial, { headers: { 'Content-Type': 'text/event-stream' } }),
    append, () => {}), /中断/);
  assert.equal(answer, '完整回复已收到');
});
