import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';

const source = await fs.readFile(new URL('../src/callContent.ts', import.meta.url), 'utf8');
const code = ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2022 } }).outputText;
const { currentTrialMessages, newSessionMessages, previewCallContent, readRecordedDialogue } = await import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'));

test('formats a captured JSON body without rounding identifiers or changing field values', () => {
  const body = '{"id":9223372036854775807,"file":"YQ==","text":"[一,二]: c","empty":[ ],"number":1.30e+10}';
  const preview = previewCallContent(body, 'application/json; charset=utf-8', true);
  assert.equal(preview.formatted, '{\n  "id": 9223372036854775807,\n  "file": "YQ==",\n  "text": "[一,二]: c",\n  "empty": [],\n  "number": 1.30e+10\n}');
});

test('lifts model and conversation out of a recorded prompt while retaining formatted parameters', () => {
  const body = '{"model":"fixture","stream":true,"messages":[{"role":"system","content":"限一句"},{"role":"user","content":[{"type":"text","text":"你好"}]}],"stream_options":{"include_usage":true}}';
  const preview = previewCallContent(body, 'application/json', true, true);
  assert.equal(preview.model, 'fixture');
  assert.equal(preview.streaming, true);
  assert.deepEqual(preview.messages.map(({ role, text }) => [role, text]), [['system', '限一句'], ['user', '你好']]);
  assert.match(preview.formatted, /"include_usage": true/);
});

test('combines completed SSE answer fragments and preserves separate choices and reasoning', () => {
  const body = [
    'data: {"model":"fixture","choices":[{"index":0,"delta":{"reasoning_content":"构思"}},{"index":1,"delta":{"content":"另一个回答"}}]}',
    'data: {"choices":[{"index":0,"delta":{"content":"你"}}]}',
    'data: {"choices":[{"index":0,"delta":{"content":"好"}}]}',
    'data: {"choices":[],"usage":{"prompt_tokens_details":{"cached_tokens":0}}}',
    'data: [DONE]',
  ].join('\r\n\r\n') + '\r\n\r\ndata: {"choices":[';
  const preview = previewCallContent(body, 'text/event-stream', false, true);
  assert.equal(preview.events, 5);
  assert.equal(preview.partialEvent, true);
  assert.deepEqual(preview.messages.map(({ text }) => text), ['你好', '另一个回答']);
  assert.equal(preview.messages[0].reasoning, '构思');
  assert.match(preview.formatted, /"cached_tokens": 0/);
});

test('reads named SSE events, text and incomplete payloads without inventing a chat transcript', () => {
  const events = 'event: progress\ndata: {"value":10}\n\nevent: result\ndata: 第一行\ndata: 第二行\n\n';
  const preview = previewCallContent(events, 'text/event-stream', true);
  assert.match(preview.formatted, /事件 1 · progress\n\{\n  "value": 10/);
  assert.match(preview.formatted, /result\n第一行\n第二行/);
  assert.deepEqual(preview.messages, []);
  assert.equal(previewCallContent('{"arg":', 'application/json', false, true).formatted, '{"arg":');
  assert.equal(previewCallContent('a'.repeat(129 * 1024), 'text/plain', true).formatted, undefined);
});

test('a repeat prompt stays in its own round while the included chat history is removed', () => {
  const previous = readRecordedDialogue('data: {"choices":[{"delta":{"reasoning_content":"思考","content":"你好"}}]}\n\n', 'text/event-stream', true);
  previous.unshift({ role: 'user', text: '你好' });
  const request = readRecordedDialogue('{"messages":[{"role":"user","content":"你好"},{"role":"assistant","content":"\\n\\n你好"},{"role":"user","content":"你好"}]}', 'application/json', true);
  assert.deepEqual(newSessionMessages(previous, request), [request[2]]);
  assert.deepEqual(newSessionMessages(previous, [request[2]]), [request[2]]);
  assert.equal(previous[1].reasoning, '思考');
});

test('removes retained context after older turns are dropped and keeps newly recovered messages', () => {
  const system = { role: 'system', text: '系统说明' };
  const older = { role: 'user', text: '旧问题' };
  const first = { role: 'user', text: '第一问' };
  const reply = { role: 'assistant', text: '第一答' };
  const second = { role: 'user', text: '第二问' };
  const recovered = { role: 'assistant', text: '第二答' };
  const prompt = { role: 'user', text: '第三问' };
  assert.deepEqual(newSessionMessages([system, older, first, reply, second], [system, first, reply, second, recovered, prompt]), [recovered, prompt]);
  assert.deepEqual(newSessionMessages([], [first, reply, prompt]), [first, reply, prompt]);
});

test('reads archived conversation text beyond the formatted preview limit', () => {
  const content = 'a'.repeat(129 * 1024);
  const request = JSON.stringify({ messages: [{ role: 'user', content }] });
  assert.deepEqual(readRecordedDialogue(request, 'application/json', false), []);
  assert.equal(readRecordedDialogue(request, 'application/json', true)[0].text, content);
});

test('each recorded trial turn uses its own prompt even when another turn is missing', () => {
  const request = readRecordedDialogue(JSON.stringify({ messages: [
    { role: 'system', content: '答一句话' },
    { role: 'user', content: '你好' },
    { role: 'assistant', content: '很高兴见到你' },
    { role: 'user', content: '你好' },
  ] }), 'application/json', true);
  assert.deepEqual(currentTrialMessages(request), [request[3]]);
  assert.deepEqual(currentTrialMessages(request.slice(0, 1)), []);
});
