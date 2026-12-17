export interface InterfaceSpecification {
  code: string;
  label: string;
  purpose: string;
  path?: string | null;
  method?: string | null;
  selector?: string | null;
  fixed: boolean;
  aiService?: boolean;
  upstreamModelMapping?: boolean;
  sample?: Record<string,unknown>;
}

export type SelectedUpstream = {
  upstreamId: string;
  name?: string;
  aiProvider?: string;
  aiAddressMode?: 'BASE_URL' | 'ENDPOINT';
  aiAddressPath?: string;
};

export function acceptsAiService(contract: InterfaceSpecification | undefined) {
  if (!contract) return false;
  return contract.aiService ?? (contract.code === 'MODEL' || contract.code.startsWith('OPENAI_'));
}

export function allowsAiPathOverride(contract: InterfaceSpecification | undefined) {
  return acceptsAiService(contract) && (contract?.code === 'VLLM_RERANK' || contract?.code === 'COHERE_RERANK');
}

// A provider address suggests a path; resolving the service again must not
// replace a saved interface-level override.
export function resolvedAiPath(path: string, suggestion: string, contract: InterfaceSpecification | undefined) {
  return allowsAiPathOverride(contract) && path ? path : suggestion;
}

export function providerPath(upstream: SelectedUpstream, contract: InterfaceSpecification | undefined) {
  if (!acceptsAiService(contract) || !contract?.path) return '';
  const suffix = contract.path.replace(/^\/v\d+(?=\/)/, '');
  const addressPath = upstream.aiAddressPath ?? '';
  if (upstream.aiAddressMode === 'BASE_URL') return addressPath + suffix;
  return addressPath.endsWith(suffix) ? addressPath : '';
}

export const formProtocols = [
  'OPENAI_EMBEDDINGS', 'VLLM_RERANK', 'COHERE_RERANK',
  'OPENAI_TRANSCRIPTIONS', 'OPENAI_SPEECH', 'OPENAI_IMAGE_GENERATION', 'OPENAI_IMAGE_EDIT',
];
