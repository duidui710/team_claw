const MAX_PREVIEW_CHARS = 128 * 1024;

type ObjectValue = Record<string, unknown>;
export type CallMessage = { role: string; text: string; reasoning?: string };
type Preview = {
  kind: 'JSON' | 'SSE' | '文本';
  formatted?: string;
  model?: string;
  streaming?: boolean;
  messages?: CallMessage[];
  events?: number;
  partialEvent?: boolean;
};

function object(value: unknown): ObjectValue | undefined {
  if (value && typeof value === 'object' && !Array.isArray(value)) return value as ObjectValue;
}

function string(value: unknown): string {
  return typeof value === 'string' ? value : '';
}

// Format validated JSON without reserializing numbers such as 64-bit IDs.
function indentJson(source: string): string {
  let depth = 0;
  const newline = () => '\n' + '  '.repeat(Math.min(depth, 24));
  return source.replace(/"(?:[^"\\]|\\.)*"|\s+|[{}\[\],:]/g, (token, offset: number) => {
    if (token[0] === '"') return token;
    if (token === ':') return ': ';
    if (token === ',') return ',' + newline();
    if (token === '{' || token === '[') {
      depth++;
      let position = offset + 1;
      while (/\s/.test(source[position] || '')) position++;
      const next = source[position];
      return token + (next === '}' || next === ']' ? '' : newline());
    }
    if (token === '}' || token === ']') {
      depth--;
      let position = offset - 1;
      while (/\s/.test(source[position] || '')) position--;
      const previous = source[position];
      return (previous === '{' || previous === '[' ? '' : newline()) + token;
    }
    return '';
  });
}

function parseJson(source: string, includeFormatted: boolean) {
  try {
    const value: unknown = JSON.parse(source);
    return { value, formatted: includeFormatted ? indentJson(source) : undefined };
  } catch {
    return undefined;
  }
}

function partText(value: unknown) {
  if (!Array.isArray(value)) return string(value);
  return value.map(item => string(object(item)?.text)).filter(Boolean).join('\n');
}

function message(value: unknown, defaultRole: string): CallMessage | undefined {
  const data = object(value);
  if (!data) return undefined;
  const text = partText(data.content) || string(data.refusal);
  const reasoning = string(data.reasoning_content) || string(data.reasoning);
  if (!text && !reasoning) return undefined;
  return { role: string(data.role) || defaultRole, text, reasoning };
}

function jsonPreview(source: string, modelChat: boolean, includeFormatted = true): Preview {
  const parsed = parseJson(source, includeFormatted);
  if (!parsed) return { kind: '文本', formatted: source };
  const data = object(parsed.value);
  const formatted = { kind: 'JSON' as const, formatted: parsed.formatted };
  if (!modelChat || !data) return formatted;
  const entries = Array.isArray(data.messages) ? data.messages
    : Array.isArray(data.choices) ? data.choices.map(choice => object(choice)?.message) : [];
  return {
    ...formatted,
    model: string(data.model),
    streaming: typeof data.stream === 'boolean' ? data.stream : undefined,
    messages: entries.map(item => message(item, 'assistant')).filter(item => item !== undefined),
  };
}

function streamPreview(source: string, modelChat: boolean, includeFormatted = true): Preview {
  const blocks = source.replace(/\r\n?/g, '\n').split('\n\n');
  const partialEvent = Boolean(blocks.pop()?.trim());
  const events: string[] = [];
  const replies = new Map<number, CallMessage>();
  let model = '';
  for (const block of blocks) {
    const lines = block.split('\n');
    const data = lines.filter(line => line.startsWith('data:')).map(line => line.slice(5).replace(/^ /, '')).join('\n');
    if (!data) continue;
    const frame = parseJson(data, includeFormatted);
    if (includeFormatted) {
      const name = lines.find(line => line.startsWith('event:'))?.slice(6).trim();
      events.push('事件 ' + (events.length + 1) + (name ? ' · ' + name : '') + '\n' + (frame?.formatted || data));
    }
    if (!modelChat) continue;
    const payload = object(frame?.value);
    model ||= string(payload?.model);
    if (!Array.isArray(payload?.choices)) continue;
    for (const choice of payload.choices) {
      const item = object(choice);
      const fragment = message(item?.delta, 'assistant');
      if (!fragment) continue;
      const index = typeof item?.index === 'number' ? item.index : 0;
      const reply = replies.get(index);
      if (reply) {
        reply.text += fragment.text;
        reply.reasoning = (reply.reasoning || '') + (fragment.reasoning || '');
      } else replies.set(index, fragment);
    }
  }
  return { kind: 'SSE', formatted: includeFormatted ? events.join('\n\n') || source : undefined, model, streaming: true,
    messages: [...replies.entries()].sort(([a], [b]) => a - b).map(([, reply]) => reply),
    events: events.length, partialEvent };
}

export function previewCallContent(source: string, mediaType: string, complete: boolean, modelChat = false): Preview {
  const type = mediaType.split(';', 1)[0].trim().toLowerCase();
  const sse = type === 'text/event-stream';
  const json = type.endsWith('/json') || type.endsWith('+json') || /^\s*[{\[]/.test(source);
  if (source.length > MAX_PREVIEW_CHARS) return { kind: sse ? 'SSE' : json ? 'JSON' : '文本' };
  if (sse) return streamPreview(source, modelChat);
  if (json && complete) return jsonPreview(source, modelChat);
  return { kind: json ? 'JSON' : '文本', formatted: source };
}

export function readableMessages(messages: CallMessage[] = []) {
  return messages.map(message => ({ ...message, text: message.text.trim(), reasoning: message.reasoning?.trim() }))
    .filter(message => message.text || message.reasoning);
}

export function readRecordedDialogue(source: string, mediaType: string, complete: boolean) {
  if (mediaType.split(';', 1)[0].trim().toLowerCase() === 'text/event-stream') {
    return readableMessages(streamPreview(source, true, false).messages);
  }
  return complete ? readableMessages(jsonPreview(source, true, false).messages) : [];
}

export function newSessionMessages(previous: CallMessage[], request: CallMessage[]) {
  // The final message is this turn's input even when the user repeats a prompt.
  let repeated = 0;
  for (const known of previous) {
    if (repeated >= request.length - 1) break;
    const candidate = request[repeated];
    if (known.role === candidate.role && known.text === candidate.text &&
      (known.text || known.reasoning === candidate.reasoning)) repeated++;
  }
  return request.slice(repeated);
}

export function currentTrialMessages(request: CallMessage[]) {
  // Text trial requests include their context and end with one new user message.
  const latest = [...request].reverse().find(message => message.role === 'user');
  return latest ? [latest] : [];
}
