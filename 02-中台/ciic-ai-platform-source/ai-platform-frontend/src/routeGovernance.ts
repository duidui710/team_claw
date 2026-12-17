import { api, command, query } from './api';
import { followOperation } from './operation-tracking';
import type { PolicyMenuItem } from './policyNavigation';

export type RouteRule = {
  name: string;
  title?: string;
  managementMode?: string;
  policyField?: string;
  policyType?: string;
  editScope?: string;
  editTarget?: string;
  configurationOrigin?: string;
  configured: boolean;
  enabled?: boolean;
  editable?: boolean;
  runtimeState?: string;
  headersAndQueryOnly?: boolean;
};

export type LiveRule = {
  enabled: boolean;
  state: string;
  scope?: string;
  omitFields?: string[];
  headersAndQueryOnly?: boolean;
};

export type LiveGovernance = {
  entries: Record<string, LiveRule>;
  extraRules: PolicyMenuItem[];
  openExtra: (key: string) => void;
  load: (key: string) => Promise<{
    configuration?: any;
    enabled: boolean;
    probe?: { expectedStatus: number };
    save: (value: any) => Promise<void>;
  }>;
};

const base = '/platform/gateway/configurations';
const routeQuery = (target: string) => '?' + query({ scope: 'ROUTE', target });
export const listRouteRules = (target: string, signal?: AbortSignal) =>
  api<{ items: RouteRule[] }>(base + '/plugins' + routeQuery(target), { signal });

const accessPolicies = {
  requestBlocking: {
    plugin: 'request-block',
    config: { urlContains: 'block_urls', urlEquals: 'block_exact_urls', headerContains: 'block_headers',
      bodyContains: 'block_bodies', caseSensitive: 'case_sensitive', statusCode: 'blocked_code' },
    input: { urlContains: 'urls', urlEquals: 'exactUrls', headerContains: 'headers',
      bodyContains: 'bodies', caseSensitive: 'caseSensitive', statusCode: 'statusCode' },
    lists: ['urlContains', 'urlEquals', 'headerContains', 'bodyContains'],
  },
  ipAccess: {
    plugin: 'ip-restriction',
    config: { allowCidrs: 'allow', denyCidrs: 'deny', sourceType: 'ip_source_type', headerName: 'ip_header_name',
      statusCode: 'status', message: 'message' },
    input: { allowCidrs: 'allow', denyCidrs: 'deny', sourceType: 'sourceType', headerName: 'headerName',
      statusCode: 'statusCode', message: 'message' },
    lists: ['allowCidrs', 'denyCidrs'],
  },
  cors: {
    plugin: 'cors',
    config: { allowedOrigins: 'allow_origins', allowedOriginPatterns: 'allow_origin_patterns', allowedMethods: 'allow_methods',
      allowedHeaders: 'allow_headers', exposedHeaders: 'expose_headers', allowCredentials: 'allow_credentials',
      maxAgeSeconds: 'max_age' },
    input: { allowedOrigins: 'origins', allowedOriginPatterns: 'originPatterns', allowedMethods: 'methods',
      allowedHeaders: 'headers', exposedHeaders: 'exposeHeaders', allowCredentials: 'allowCredentials',
      maxAgeSeconds: 'maxAge' },
    lists: ['allowedOrigins', 'allowedOriginPatterns', 'allowedMethods', 'allowedHeaders', 'exposedHeaders'],
  },
} satisfies Record<string, { plugin: string; config: Record<string, string>; input: Record<string, string>; lists: string[] }>;

export const directPolicyNames = Object.entries(accessPolicies).map(([key, value]) => [key, value.plugin] as const);

export async function finishRuleMutation(result: any) {
  if (result.state === 'SUCCEEDED') return;
  if (!result.operationId) throw new Error('未确认保存结果，请重新读取当前接口规则。');
  const operation = await followOperation(
    signal => api('/capability-operations/' + encodeURIComponent(result.operationId), { signal }),
    () => {},
    AbortSignal.timeout(120000),
  );
  if (operation.state !== 'SUCCEEDED') {
    throw new Error('规则应用未完成' + (operation.errorCode ? '（' + operation.errorCode + '）' : '。'));
  }
}

export function routePluginPath(target: string, plugin: string) {
  return base + '/plugins/' + encodeURIComponent(plugin) + routeQuery(target);
}

export async function openRoutePolicy(target: string, key: string, binding?: RouteRule) {
  if (binding?.managementMode === 'BUSINESS_POLICY') {
    const path = routePluginPath(target, binding.name);
    const view = await api(path);
    if (!view.editable || view.policyField !== key) throw new Error('当前规则的配置已变化，请刷新后重试。');
    const original = view.editableConfiguration;
    return {
      enabled: Boolean(original.enabled), configuration: original.settings.policy,
      probe: original.settings.probeExpectedStatus == null ? undefined : { expectedStatus: original.settings.probeExpectedStatus },
      save: async (next: any) => {
        const settings = { ...original.settings, policy: next[key] ?? null };
        if (key === 'staticResponse' && next.probe) settings.probeExpectedStatus = next.probe.expectedStatus;
        await finishRuleMutation(await command(path, { configuration: { ...original, enabled: Boolean(next[key]), settings } },
          view.configurationVersion, 'PUT'));
      },
    };
  }
  const access = accessPolicies[key as keyof typeof accessPolicies];
  if (!access) throw new Error('当前接口无法使用这条规则，请重新读取规则目录。');
  const path = base + '/business/' + access.plugin + '?' + query({ target });
  const view = await api(path);
  if (!view.editable) throw new Error('此规则由其他生效范围维护，请从共享治理调整。');
  const original = view.editableConfiguration;
  const configuration = Object.fromEntries(Object.entries(access.config)
    .filter(([, value]) => original.settings?.[value] !== undefined)
    .map(([field, value]) => [field, original.settings[value]]));
  return {
    enabled: Boolean(original.enabled), configuration,
    save: async (next: any) => {
      const enabled = Boolean(next[key]);
      const data = next[key] ?? configuration;
      const fields = Object.fromEntries(Object.entries(access.input).map(([field, input]) =>
        [input, data[field] ?? (access.lists.includes(field) ? [] : null)]));
      await finishRuleMutation(await command(path, { configuration: { ...fields, enabled } }, view.configurationVersion, 'PUT'));
    },
  };
}
