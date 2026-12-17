const nonModelTypes = new Set(['HTTP', 'OCR', 'WORKFLOW', 'MCP']);

/** Empty cost state, not a monetary amount. A missing/older API field is not proof of completion. */
export function missingCallCostLabel(call: {
  capabilityType?: unknown;
  finishedAt?: unknown;
  usage?: unknown;
  source?: unknown;
}) {
  if (typeof call.capabilityType === 'string' && nonModelTypes.has(call.capabilityType)
      && typeof call.finishedAt === 'string' && Number.isFinite(Date.parse(call.finishedAt)) && call.usage == null) {
    return '无模型费用';
  }
  return call.source === 'TRIAL' ? '等待估算' : '等待核算';
}
