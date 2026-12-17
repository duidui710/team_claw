export const capabilityTypes: Record<string, string> = {
  MODEL: '模型服务',
  HTTP: 'HTTP 接口',
  OCR: 'OCR 识别',
  WORKFLOW: '工作流',
  MCP: 'MCP 工具',
};

export const capabilityConnectionTypes = {
  MODEL: capabilityTypes.MODEL,
  HTTP: capabilityTypes.HTTP,
  MCP: capabilityTypes.MCP,
};

export function invocationScopeLabel(item: {
  path: string;
  logicalModel?: string;
  operation?: { method: string; jsonField?: string; jsonValue?: string };
}) {
  const operation=item.operation;
  const endpoint=operation ? operation.method+' '+item.path : item.path;
  const selector=operation?.jsonField ? operation.jsonField+' = '+operation.jsonValue
    : item.logicalModel ? 'model = '+item.logicalModel : '';
  return selector ? endpoint+' · '+selector : endpoint;
}

/** A path is not an identity: several interfaces can share it (e.g. model routing). */
export function interfaceChoiceLabel(item: Parameters<typeof invocationScopeLabel>[0] & {key?: string}, index: number) {
  const scope = item.path ? invocationScopeLabel(item) : '';
  return `${index + 1}. ${item.key || '未命名接口'}${scope ? ' · ' + scope : ''}`;
}

export type GrantInterfaceScope = Parameters<typeof invocationScopeLabel>[0] & {
  interfaceId: string;
  key: string;
};

export function grantInterfaceLabels(grant: {
  interfaceIds?: string[];
  interfaceScopes?: GrantInterfaceScope[];
}) {
  const requested = new Set(grant.interfaceIds ?? []);
  const labels = [];
  for (const scope of grant.interfaceScopes ?? []) {
    if (!requested.delete(scope.interfaceId)) continue;
    labels.push({ key: scope.key, endpoint: invocationScopeLabel(scope) });
  }
  return { labels, unknownCount: requested.size };
}
