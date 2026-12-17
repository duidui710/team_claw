import type { CallParameter, PublishedCallGuide } from './published-call-guide';

export const parameterKey = (field: CallParameter) => field.location + ':' + field.name;

export function editableExampleField(guide: PublishedCallGuide, field: CallParameter) {
  return !field.fixed && (guide.transport === 'JSON' || guide.transport === 'MULTIPART')
    && (field.location === 'BODY' || field.location === 'HEADER' &&
      !['authorization', 'cookie', 'content-type', 'content-length', 'transfer-encoding'].includes(field.name.toLowerCase()));
}

export function fieldChoices(field: CallParameter): unknown[] {
  if (Array.isArray(field.constraints.enum)) return field.constraints.enum;
  return field.type === 'boolean' ? [true, false] : [];
}

function pathFor(field: CallParameter) {
  return field.requestPath || [field.name];
}

function lookup(branch: unknown, path: string[]): unknown {
  for (const key of path) {
    if (branch === null || typeof branch !== 'object' || !Object.hasOwn(branch, key)) return;
    branch = (branch as Record<string, unknown>)[key];
  }
  return branch;
}

export function initialExampleValue(guide: PublishedCallGuide, field: CallParameter) {
  const sample = lookup(field.location === 'HEADER' ? guide.headers : guide.request, pathFor(field));
  const choices = fieldChoices(field);
  const value = sample !== undefined ? sample : field.defaultValue !== undefined ? field.defaultValue : choices[0];
  if (choices.length) {
    const encoding = JSON.stringify(value);
    return choices.some(choice => JSON.stringify(choice) === encoding) ? encoding! : JSON.stringify(choices[0])!;
  }
  if (value === undefined) return '';
  return ['string', 'file'].includes(field.type) ? String(value) : JSON.stringify(value, null, 2);
}

function readValue(field: CallParameter, raw: string): unknown {
  const choices = fieldChoices(field);
  if (choices.length) {
    const selected = choices.findIndex(choice => JSON.stringify(choice) === raw);
    if (selected < 0) throw Error('请选择一个取值。');
    return choices[selected];
  }
  if (field.type === 'file') {
    if (!raw.trim()) throw Error('请填写本地文件路径。');
    return raw;
  }
  if (field.type === 'string') return raw;
  if (field.type === 'integer' || field.type === 'number') {
    const value = Number(raw);
    if (!raw.trim() || !Number.isFinite(value) || field.type === 'integer' && !Number.isSafeInteger(value)) {
      throw Error(field.type === 'integer' ? '请填写整数。' : '请填写数字。');
    }
    return value;
  }
  let value: unknown;
  try { value = JSON.parse(raw); }
  catch { throw Error('请填写有效的 JSON。'); }
  const type = value === null ? 'null' : Array.isArray(value) ? 'array' : typeof value;
  if (field.type !== '任意类型' && !field.type.split(' | ').includes(type)) {
    throw Error('取值须符合 ' + field.type + ' 类型。');
  }
  return value;
}

function checkLimits(field: CallParameter, value: unknown) {
  const { minimum, maximum, minLength, maxLength, minItems, maxItems } = field.constraints;
  if (typeof value === 'number' &&
      (typeof minimum === 'number' && value < minimum || typeof maximum === 'number' && value > maximum)) {
    throw Error('数值超出允许范围。');
  }
  if (typeof value === 'string') {
    if (field.location === 'HEADER' && /[\r\n]/.test(value)) throw Error('请求头不能换行。');
    const length = [...value].length;
    if (typeof minLength === 'number' && length < minLength || typeof maxLength === 'number' && length > maxLength) {
      throw Error('文本长度超出允许范围。');
    }
  }
  if (Array.isArray(value) &&
      (typeof minItems === 'number' && value.length < minItems || typeof maxItems === 'number' && value.length > maxItems)) {
    throw Error('列表项数超出允许范围。');
  }
}

function write(branch: Record<string, unknown>, [key, ...rest]: string[], value: unknown): Record<string, unknown> {
  if (!rest.length) return { ...branch, [key]: value };
  const current = Object.hasOwn(branch, key) ? branch[key] : undefined;
  const child = current && typeof current === 'object' && !Array.isArray(current) ? current : {};
  return { ...branch, [key]: write(child as Record<string, unknown>, rest, value) };
}

export function configureExample(guide: PublishedCallGuide, edits: Record<string, string>) {
  let request = { ...guide.request };
  const headers = { ...guide.headers };
  const errors: Record<string, string> = {};
  const fields = guide.parameters.filter(field => editableExampleField(guide, field))
    .sort((left, right) => pathFor(left).length - pathFor(right).length);
  for (const field of fields) {
    const key = parameterKey(field);
    if (!Object.hasOwn(edits, key)) {
      if (!field.required && field.location === 'BODY' && !field.requestPath) delete request[field.name];
      if (!field.required && field.location === 'HEADER') delete headers[field.name];
      continue;
    }
    try {
      const value = readValue(field, edits[key]!);
      checkLimits(field, value);
      if (field.location === 'BODY') request = write(request, pathFor(field), value);
      else Object.defineProperty(headers, field.name, { value: String(value), enumerable: true, configurable: true });
    } catch (error) {
      errors[key] = error instanceof Error ? error.message : '请检查参数取值。';
    }
  }
  return { guide: { ...guide, request, headers }, errors };
}
