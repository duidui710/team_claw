export type CallParameter = {
  name: string;
  label: string;
  location: 'BODY' | 'QUERY' | 'HEADER' | 'EVENT';
  type: string;
  required: boolean;
  fixed: boolean;
  fixedValue?: unknown;
  defaultValue?: unknown;
  constraints: Record<string, unknown>;
  trialControl?: 'prompt' | 'text' | 'lines' | 'audio' | 'image';
  trialDefault?: unknown;
  requestPath?: string[];
};

export type ChatThinking = {
  toggleField?: 'enable_thinking' | 'chat_template_kwargs.enable_thinking' | 'UNAVAILABLE';
  defaultEnabled?: boolean;
  effortValues?: string[];
  defaultEffort?: string;
};

export type PublishedCallGuide = {
  method?: string | null;
  transport: 'JSON' | 'MULTIPART' | 'MCP' | 'WEBSOCKET';
  model?: string | null;
  parameters: CallParameter[];
  request: Record<string, unknown>;
  headers: Record<string, string>;
  fieldsDeclared: boolean;
  chatThinking?: ChatThinking;
};

const shell = (value: string) => "'" + value.replaceAll("'", "'\"'\"'") + "'";

export function parameterValue(value: unknown) {
  return typeof value === 'string' ? value : JSON.stringify(value);
}

export function requestExample(guide: PublishedCallGuide, url: string, applicationKey: boolean, protocol?: string) {
  if (!url || !guide.method) return '';
  if (guide.transport === 'WEBSOCKET') {
    const wsUrl = new URL(url.replace(/^http/, 'ws'));
    wsUrl.searchParams.set('model', guide.model || '<模型名>');
    const authorization = applicationKey ? ',\n    header={"Authorization": "Bearer " + os.environ["APP_KEY"]}' : '';
    return [
      "python3 - <<'PY'",
      'import json, os',
      'from websocket import create_connection',
      'ws = create_connection(' + JSON.stringify(wsUrl.toString()) + authorization + ', timeout=20)',
      'try:',
      '    ws.send(json.dumps({"type": "conversation.item.create", "item": {',
      '        "type": "message", "role": "user",',
      '        "content": [{"type": "input_text", "text": "你好"}]}}))',
      '    ws.send(json.dumps({"type": "response.create", "response": {"output_modalities": ["text"]}}))',
      '    while True:',
      '        event = json.loads(ws.recv())',
      '        if event.get("type") == "response.output_text.delta":',
      '            print(event.get("delta", ""), end="", flush=True)',
      '        if event.get("type") == "error":',
      '            raise RuntimeError(event.get("error"))',
      '        if event.get("type") == "response.done":',
      '            break',
      'finally:',
      '    ws.close()',
      'PY',
    ].join('\n');
  }

  const curl = 'curl --fail-with-body --silent --show-error' + (guide.request.stream === true ? ' --no-buffer' : '');
  const parts = [curl, '--request ' + shell(guide.method), '--url ' + shell(url)];
  if (applicationKey) parts.push('--header "Authorization: Bearer ${APP_KEY}"');
  for (const [name, value] of Object.entries(guide.headers)) parts.push('--header ' + shell(name + ': ' + value));
  const entries = Object.entries(guide.request);
  if (guide.transport === 'MULTIPART') {
    const files = new Set(guide.parameters.filter(field => field.type === 'file').map(field => field.name));
    for (const [name, value] of entries) {
      const isFile = files.has(name);
      parts.push((isFile ? '--form ' : '--form-string ') + shell(name + '=' + (isFile ? '@' : '') + parameterValue(value)));
    }
  } else if (entries.length || guide.transport === 'MCP') {
    parts.push('--header ' + shell('Content-Type: application/json'));
    parts.push('--data-raw ' + shell(JSON.stringify(guide.request, null, 2)));
  }
  if (protocol === 'OPENAI_SPEECH') parts.push('--output speech.audio');
  return parts.join(' \\\n  ');
}
