// Market labels. Higress authenticates the caller in all three modes.
export const upstreamAuthModes = [
  {value: 'GATEWAY_ONLY', label: '仅网关鉴权', help: 'Higress 校验调用方 Key，不把它转发给上游。'},
  {value: 'FIXED_UPSTREAM_CREDENTIAL', label: '使用固定上游凭据', help: 'Higress 校验调用方 Key 后，使用服务配置中的固定凭据访问上游。'},
  {value: 'PASS_THROUGH', label: '透传调用方 Key', help: 'Higress 校验后原样转发调用方 Key；这把 Key 必须同时被上游认可。市场试用 Key 不会发给上游。'},
] as const;

export function upstreamAuthLabel(value: unknown) {
  return upstreamAuthModes.find(mode => mode.value === value)?.label ?? '鉴权方式待确认';
}
