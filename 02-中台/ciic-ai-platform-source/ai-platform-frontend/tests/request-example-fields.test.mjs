import test from 'node:test';
import assert from 'node:assert/strict';
import { configureExample, initialExampleValue } from '../src/request-example-fields.ts';
import { requestExample } from '../src/published-call-guide.ts';

function body(name, type, extra = {}) {
  return { name, type, label: name, location: 'BODY', required: false, fixed: false, constraints: {}, ...extra };
}

test('configured chat examples keep the fixed model and emit selected values with their JSON types', () => {
  const toggle = body('chat_template_kwargs.enable_thinking', 'boolean', {
    requestPath: ['chat_template_kwargs', 'enable_thinking'], defaultValue: false,
  });
  const guide = {
    method: 'POST', transport: 'JSON', headers: {},
    request: { model: 'published', messages: [{ role: 'user', content: 'Hi' }], stream: false },
    parameters: [
      body('model', 'string', { fixed: true, required: true }),
      body('messages', 'array', { required: true }),
      body('stream', 'boolean'), toggle, body('temperature', 'number'),
      body('reasoning_effort', 'string', { constraints: { enum: ['low', 'high'] } }),
    ],
  };
  assert.equal(initialExampleValue(guide, toggle), 'false');
  assert.deepEqual(configureExample(guide, {}).guide.request, { model: 'published', messages: guide.request.messages });
  const configured = configureExample(guide, {
    'BODY:model': 'different',
    'BODY:chat_template_kwargs.enable_thinking': 'false',
    'BODY:temperature': '0',
    'BODY:reasoning_effort': '"high"',
    'BODY:stream': 'true',
  });
  assert.deepEqual(configured.errors, {});
  assert.deepEqual(configured.guide.request, {
    model: 'published', messages: guide.request.messages, stream: true,
    chat_template_kwargs: { enable_thinking: false }, temperature: 0, reasoning_effort: 'high',
  });
  const command = requestExample(configured.guide, 'http://localhost/v1/chat/completions', true);
  assert.match(command, /--no-buffer/);
  assert.match(command, /Authorization: Bearer \$\{APP_KEY\}/);
  assert.deepEqual(guide.request, { model: 'published', messages: guide.request.messages, stream: false });
});

test('invalid values and undeclared options cannot change a generated request', () => {
  const guide = {
    method: 'POST', transport: 'JSON', headers: {},
    request: { action: 'lookup' },
    parameters: [body('count', 'integer', { constraints: { minimum: 1, maximum: 5 } }), body('args', 'array')],
  };
  const result = configureExample(guide, { 'BODY:count': '9', 'BODY:args': '{}', 'BODY:undeclared': 'yes' });
  assert.deepEqual(result.guide.request, guide.request);
  assert.deepEqual(Object.keys(result.errors), ['BODY:count', 'BODY:args']);
});
