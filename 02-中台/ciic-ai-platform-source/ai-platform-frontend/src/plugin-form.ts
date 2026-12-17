export type ValueType = 'object' | 'array' | 'string' | 'number' | 'integer' | 'boolean' | 'null';
export type FormSchema = {
  title?: string; description?: string; type?: ValueType | ValueType[]; format?: string; $ref?: string;
  'x-scope'?: 'GLOBAL' | 'INSTANCE'; properties?: Record<string, FormSchema>; required?: string[]; definitions?: Record<string, FormSchema>; $defs?: Record<string, FormSchema>;
  additionalProperties?: boolean | FormSchema; patternProperties?: Record<string, FormSchema>;
  items?: FormSchema; enum?: (string | number | boolean | null)[]; const?: string | number | boolean | null;
  anyOf?: FormSchema[]; oneOf?: FormSchema[]; allOf?: FormSchema[];
  minLength?: number; maxLength?: number; minimum?: number; maximum?: number; pattern?: string;
  minItems?: number; maxItems?: number; readOnly?: boolean; writeOnly?: boolean;
};
export const record = (value: unknown): Record<string, unknown> => value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {};
export const mask = '[已隐藏凭据]';
export function hasMask(value: unknown): boolean {
  return value === mask || (!!value && typeof value === 'object' && Object.values(value).some(hasMask));
}
export function resolveSchema(schema: FormSchema, root: FormSchema, seen = new Set<string>()): FormSchema {
  let result: FormSchema = {};
  const ref = schema.$ref;
  if (ref?.startsWith('#/') && !seen.has(ref)) {
    const target = ref.slice(2).split('/').reduce<unknown>((node, key) => {
      const decoded = key.replace(/~1/g, '/').replace(/~0/g, '~');
      return Object.hasOwn(record(node), decoded) ? record(node)[decoded] : undefined;
    }, root);
    if (target && typeof target === 'object') result = resolveSchema(target as FormSchema, root, new Set([...seen, ref]));
  }
  function merge(left: FormSchema, right: FormSchema): FormSchema {
    const out = { ...left, ...right };
    if (left.properties || right.properties) out.properties = { ...left.properties, ...right.properties };
    if (left.required || right.required) out.required = [...new Set([...(left.required || []), ...(right.required || [])])];
    return out;
  }
  for (const member of schema.allOf || []) result = merge(result, resolveSchema(member, root, seen));
  const { $ref, allOf, ...own } = schema;
  return merge(result, own);
}
export function fieldTitle(schema: FormSchema, key: string): string {
  return schema.title?.trim() || key.replace(/([a-z\d])([A-Z])/g, '$1 $2').replace(/[_-]+/g, ' ');
}
export function fieldType(schema: FormSchema, value?: unknown): ValueType | undefined {
  if (Array.isArray(schema.type)) return schema.type.find(type => matchesType(type, value)) || schema.type.find(type => type !== 'null') || 'null';
  if (schema.type) return schema.type;
  if (schema.properties || schema.patternProperties || schema.additionalProperties !== undefined) return 'object';
  if (schema.items) return 'array';
  return undefined;
}
export function matchesType(type: ValueType | undefined, value: unknown): boolean {
  if (value === undefined) return false;
  if (type === 'integer') return Number.isInteger(value);
  if (type === 'array') return Array.isArray(value);
  if (type === 'object') return value !== null && typeof value === 'object' && !Array.isArray(value);
  if (type === 'null') return value === null;
  return type === undefined || typeof value === type;
}
export function initialField(schema: FormSchema): unknown {
  if (Object.hasOwn(schema, 'const')) return schema.const;
  if (schema.enum?.length) return schema.enum[0];
  const initial: Partial<Record<ValueType, unknown>> = { object:{}, array:[], integer:0, number:0, boolean:false, string:'', null:null };
  const type = fieldType(schema);
  if (type === 'integer' || type === 'number') return schema.minimum ?? 0;
  return type ? initial[type] : undefined;
}
export function withField(value: unknown, key: string, next: unknown) {
  const copy = { ...record(value) };
  if (next === undefined) delete copy[key];
  else Object.defineProperty(copy, key, { value: next, writable: true, enumerable: true, configurable: true });
  return copy;
}
export function customField(schema: FormSchema, key: string): FormSchema | undefined {
  for (const [pattern, field] of Object.entries(schema.patternProperties || {})) {
    try { if (new RegExp(pattern).test(key)) return field; } catch { /* Unsupported regular expressions are not treated as matching. */ }
  }
  return typeof schema.additionalProperties === 'object' ? schema.additionalProperties : undefined;
}

export function variantMatches(schema: FormSchema, value: unknown) {
  if (!matchesType(fieldType(schema, value), value)) return false;
  const config = record(value);
  const fixed = Object.entries(schema.properties || {}).filter(([, child]) => Object.hasOwn(child, 'const'));
  return fixed.length ? fixed.some(([key]) => Object.hasOwn(config, key)) && fixed.every(([key, field]) =>
    config[key] === field.const || (!Object.hasOwn(config, key) && !schema.required?.includes(key))) :
    (schema.required || []).every(key => Object.hasOwn(config, key));
}

// Browser control validation does not cover unopened groups or empty lists.
export function missingRequired(schema: FormSchema, value: unknown, root = schema, label = '插件配置', required = true, depth = 0): string | undefined {
  if (depth > 24 || value === mask || (value === undefined && !required)) return;
  if (value === undefined || (required && value === '')) return label;
  const resolved = resolveSchema(schema, root);
  const choices = resolved.oneOf || resolved.anyOf;
  if (choices?.length) {
    const candidates = choices.map(child => resolveSchema(child, root)).filter(child => variantMatches(child, value));
    if (!candidates.length) return label + '的配置方式';
    if (candidates.length === 1) return missingRequired(candidates[0], value, root, label, required, depth + 1);
  }
  const type = fieldType(resolved, value);
  if (type && !matchesType(type, value)) return label;
  if (Array.isArray(value)) {
    if (value.length < (resolved.minItems ?? 0)) return label;
    for (let index = 0; index < value.length; index++) {
      const missing = missingRequired(resolved.items || {}, value[index], root, `${label}第 ${index + 1} 项`, true, depth + 1);
      if (missing) return missing;
    }
  } else if (type === 'object') {
    for (const [key, child] of Object.entries(resolved.properties || {})) {
      if (child.readOnly) continue;
      const needs = resolved.required?.includes(key) || false;
      const missing = missingRequired(child, record(value)[key], root, fieldTitle(child, key), needs, depth + 1);
      if (missing) return missing;
    }
  }
}
