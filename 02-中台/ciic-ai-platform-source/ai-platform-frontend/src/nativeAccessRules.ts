import { corsPolicyFields, readCorsPolicy } from './nativeCorsPolicy';
import { ipRestrictionFields, readIpRestriction } from './nativeIpRestriction';
import { readRequestBlocking } from './nativeRequestBlocking';

type RuleField = {
  key: string;
  label: string;
  type: 'lines' | 'text' | 'integer' | 'choice' | 'boolean';
  placeholder?: string;
  help?: string;
  min?: number;
  max?: number;
  values?: [string, string][];
  dependsOn?: [string, string];
};
type Kind = 'request-block' | 'ip-restriction' | 'cors';

const lines = (key: string, label: string, placeholder: string): RuleField =>
  ({ key, label, type: 'lines', placeholder });
const status = (key: string, label: string): RuleField =>
  ({ key, label, type: 'integer', min: 100, max: 599, placeholder: '留空使用默认值 403' });

export const nativeAccessForms: Record<Kind, RuleField[]> = {
  'request-block': [
    lines('block_urls', 'URL 包含的文本', '例如 /internal'),
    lines('block_headers', '请求头包含的文本', '例如一个特定请求头名称'),
    lines('block_bodies', '请求正文包含的文本', '例如一个需屏蔽的关键词'),
    status('blocked_code', '拦截时返回的状态码'),
    { key: 'case_sensitive', label: '匹配大小写', type: 'boolean', values: [['', '默认'], ['true', '区分'], ['false', '不区分']] },
  ],
  'ip-restriction': [
    { key: 'ip_source_type', label: '客户端 IP 来源', type: 'choice', values: [['', '默认：连接对端'], ['origin-source', '连接对端'], ['header', '可信代理的请求头']] },
    { key: 'ip_header_name', label: '来源请求头', type: 'text', placeholder: '留空使用 X-Forwarded-For', dependsOn: ['ip_source_type', 'header'],
      help: '选择由可信代理覆盖的请求头。' },
    lines('allow', '允许的地址和网段', '例如 192.0.2.0/24'),
    lines('deny', '拒绝的地址和网段', '例如 2001:db8::/32'),
    status('status', '拒绝时返回的状态码'),
    { key: 'message', label: '拒绝时返回的信息', type: 'text', placeholder: '留空使用默认信息' },
  ],
  cors: [
    lines('allow_origins', '允许的网站来源', '例如 https://app.example.com'),
    lines('allow_origin_patterns', '允许的网站来源模式', '例如 https://*.example.com'),
    lines('allow_methods', '允许的请求方法', '例如 GET 和 POST，各占一行'),
    lines('allow_headers', '允许的请求头', '例如 Content-Type'),
    lines('expose_headers', '浏览器可读取的响应头', '例如 X-Request-Id'),
    { key: 'allow_credentials', label: '允许携带 Cookie 等凭据', type: 'boolean',
      values: [['', '默认：不允许'], ['true', '允许'], ['false', '不允许']] },
    { key: 'max_age', label: '浏览器预检缓存时间（秒）', type: 'integer', min: 0, max: 2147483647,
      placeholder: '留空使用默认设置', help: '填 0 表示不缓存预检结果。' },
  ],
};

export function nativeAccessKind(name: string): Kind | undefined {
  return (Object.keys(nativeAccessForms) as Kind[]).find(key =>
    name === key || name.startsWith(key + '-') || name === key + '.internal');
}

export function inputToNativeValue(form: Kind, field: RuleField, value: string) {
  if (field.type === 'lines') {
    const entries = value.split(/\r?\n/).filter(entry => entry.trim());
    if (entries.length) return form === 'request-block' ? entries : entries.map(entry => entry.trim());
    return undefined;
  }
  if (value === '') return undefined;
  if (field.type === 'boolean') return value === 'true';
  if (field.type === 'integer') return Number(value);
  return value;
}

export function usesNativeRuleField(field: RuleField, value: unknown) {
  if (value == null) return true;
  if (field.type === 'lines') return Array.isArray(value) &&
    value.every(entry => typeof entry === 'string' && !/[\r\n]/.test(entry));
  if (field.type === 'boolean') return typeof value === 'boolean';
  if (field.type === 'integer') return typeof value === 'number';
  if (field.type === 'choice') return field.values?.some(([option]) => option === value) === true;
  return typeof value === 'string';
}

export function validateNativeAccessRule(name: string, enabled: boolean, settings: Record<string, unknown>) {
  const kind = nativeAccessKind(name);
  if (!kind) return;
  const fields = nativeAccessForms[kind];
  const editorSettings = Object.fromEntries(fields
    .filter(field => settings[field.key] != null && usesNativeRuleField(field, settings[field.key]))
    .map(field => [field.key, settings[field.key]]));
  const rule = { enabled, settings: editorSettings };
  if (kind === 'cors') corsPolicyFields(readCorsPolicy(rule));
  else if (kind === 'ip-restriction') {
    const addressFields = fields.filter(field => field.key === 'allow' || field.key === 'deny');
    if (addressFields.every(field => usesNativeRuleField(field, settings[field.key]))) ipRestrictionFields(readIpRestriction(rule));
  } else readRequestBlocking(rule);

  for (const field of fields) {
    const value = editorSettings[field.key];
    if (field.type === 'lines' && Array.isArray(value) && (value.length > 500 || value.some(entry => entry.length > 4096))) {
      throw Error(field.label + '最多 500 条，每条最多 4096 个字符。');
    }
  }
}
