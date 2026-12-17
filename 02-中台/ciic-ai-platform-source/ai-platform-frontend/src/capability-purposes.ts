export const purposeLabels = {
  CHAT: '对话与生成',
  EMBEDDING: '向量化',
  RERANK: '重排序',
  AUDIO: '语音',
  IMAGE: '图像',
  REALTIME: '实时交互',
  TOOLS: '工具',
  BUSINESS: '业务接口',
};

type Purpose = keyof typeof purposeLabels;

const legacyPurposes: Partial<Record<string, Purpose>> = {
  MODEL: 'CHAT',
  MCP: 'TOOLS',
  HTTP: 'BUSINESS',
  HTTP_FAMILY: 'BUSINESS',
  OCR: 'BUSINESS',
  WORKFLOW: 'BUSINESS',
};

export const legacyTypes: Partial<Record<Purpose, string>> = {
  CHAT: 'MODEL',
  TOOLS: 'MCP',
  BUSINESS: 'HTTP_FAMILY',
};

function isPurpose(value: unknown): value is Purpose {
  return typeof value === 'string' && Object.hasOwn(purposeLabels, value);
}

export function directoryPurpose(purpose: unknown, legacyType: unknown): Purpose | '' {
  if (isPurpose(purpose)) return purpose;
  return typeof legacyType === 'string' && Object.hasOwn(legacyPurposes, legacyType)
    ? legacyPurposes[legacyType] || '' : '';
}

export function capabilityPurposeSummary(item: { purposes?: string[]; type?: string }) {
  const declared = item.purposes?.filter(isPurpose) || [];
  const fallback = directoryPurpose(undefined, item.type);
  return (declared.length ? declared : fallback ? [fallback] : []).map(value => purposeLabels[value]).join(' · ');
}
