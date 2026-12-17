/** Decode only a unique JSON-RPC response matching the request just sent. */
type RecordValue = Record<string, unknown>;
function record(value: unknown): value is RecordValue {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

export function mcpTrialResult(body: string, id: unknown, contentType: string): RecordValue | undefined {
  if (typeof id !== 'string' && typeof id !== 'number') return;
  const payloads = /^text\/event-stream\b/i.test(contentType)
    ? body.replace(/^\uFEFF/, '').replace(/\r\n?|\n/g, '\n').split('\n\n').slice(0, -1).map(event =>
        event.split('\n').flatMap(line => line === 'data' ? [''] : line.startsWith('data:')
          ? [line.slice(5).replace(/^ /, '')] : []).join('\n')).filter(Boolean)
    : [body];
  let match: RecordValue | undefined;
  for (const wire of payloads) {
    let frame: unknown;
    try { frame = JSON.parse(wire); } catch { continue; }
    if (!record(frame) || frame.id !== id) continue;
    if (match) return;
    match = frame;
  }
  if (match?.jsonrpc === '2.0' && !Object.hasOwn(match, 'error') && record(match.result)) return match.result;
}

export type ToolParameter = {
  name: string;
  type: 'string' | 'integer' | 'number' | 'boolean' | 'object' | 'array';
  required: boolean;
  description: string;
};
export type TrialTool = {name: string; description: string; parameters?: ToolParameter[]};
const types = new Set(['string','integer','number','boolean','object','array']);
// Keep richer schemas on the existing JSON path rather than presenting a form that
// silently drops constraints, choices, or conditional fields that it cannot express.
function fields(schema: unknown): ToolParameter[] | undefined {
  const schemaKeys = new Set(['type','title','description','properties','required','additionalProperties']);
  if (!record(schema) || schema.type !== 'object' || Object.keys(schema).some(k => !schemaKeys.has(k))
      || (schema.additionalProperties !== undefined && typeof schema.additionalProperties !== 'boolean')) return;
  const properties = schema.properties === undefined ? {} : schema.properties;
  const required = schema.required === undefined ? [] : schema.required;
  if (!record(properties) || !Array.isArray(required) || required.some(k => typeof k !== 'string' || !Object.hasOwn(properties,k))) return;
  const entries = Object.entries(properties);
  if (entries.length > 64) return;
  const output: ToolParameter[] = [];
  for (const [name, field] of entries) {
    if (!name || name.length > 128 || !record(field) || typeof field.type !== 'string' || !types.has(field.type)
        || Object.keys(field).some(k => !['type','title','description'].includes(k))) return;
    output.push({name, type: field.type as ToolParameter['type'], required: required.includes(name),
      description: typeof field.description === 'string' ? field.description.slice(0,1024) : ''});
  }
  return output;
}

export function mcpTrialTools(result: RecordValue | undefined): {tools: TrialTool[]; hasMore: boolean} | undefined {
  if (!Array.isArray(result?.tools) || result.tools.length > 128) return;
  const seen = new Set<string>();
  const tools: TrialTool[] = [];
  for (const tool of result.tools) {
    if (!record(tool) || typeof tool.name !== 'string' || !tool.name.trim() || tool.name.length > 128 || seen.has(tool.name)) return;
    seen.add(tool.name);
    tools.push({name: tool.name, description: typeof tool.description === 'string' ? tool.description.slice(0,2048) : '',
      parameters: fields(tool.inputSchema)});
  }
  return {tools, hasMore: typeof result.nextCursor === 'string' && !!result.nextCursor};
}

export const toolTypeLabels: Record<ToolParameter['type'], string> = {
  string: '文本', integer: '整数', number: '数字', boolean: '是 / 否', object: 'JSON 对象', array: 'JSON 数组',
};

export function mcpTrialArguments(parameters: ToolParameter[], values: ReadonlyMap<string, string>):
    {args: RecordValue} | {error: string; field: string} {
  const args: [string, unknown][] = [];
  for (const parameter of parameters) {
    const {name, type, required} = parameter;
    const raw = values.get(name) ?? '';
    if (raw === '') {
      if (required) return {error: `请填写「${name}」。`, field:name};
      continue;
    }
    try {
      const value: unknown = type === 'string' ? raw : JSON.parse(raw);
      const valid = type === 'string' || (type === 'integer' ? Number.isSafeInteger(value)
        : type === 'number' ? Number.isFinite(value) : type === 'boolean' ? typeof value === 'boolean'
        : type === 'object' ? record(value) : Array.isArray(value));
      if (!valid) throw new TypeError();
      args.push([name, value]);
    } catch { return {error: `「${name}」需要填写${toolTypeLabels[type]}。`, field:name}; }
  }
  return {args: Object.fromEntries(args)};
}
