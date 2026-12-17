export type TokenUsage = { inputTokens: number; outputTokens: number; totalTokens: number; reasoningTokens?: number };
export type CallTiming = {
  durationMs?: number;
  firstBodyMs?: number;
  firstOutputMs?: number;
  outputSpanMs?: number;
  firstTextMs?: number;
  responseBytes?: number;
  usage?: TokenUsage;
};

function object(value: unknown): Record<string, unknown> | undefined {
  if (typeof value === 'string') {
    try { value = JSON.parse(value); } catch { return undefined; }
  }
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : undefined;
}

function nonNegative(value: unknown) {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : undefined;
}

function counts(input: unknown, output: unknown, total: unknown): TokenUsage | undefined {
  const inputTokens = nonNegative(input), outputTokens = nonNegative(output), totalTokens = nonNegative(total);
  if (inputTokens === undefined || outputTokens === undefined || totalTokens === undefined
    || ![inputTokens, outputTokens, totalTokens].every(Number.isSafeInteger)
    || inputTokens + outputTokens !== totalTokens) return;
  return { inputTokens, outputTokens, totalTokens };
}

export function hasModelStream(capabilityType: unknown, usage: unknown) {
  const fact = object(usage);
  if (fact?.interfaceProtocol) return ['OPENAI_RESPONSES', 'OPENAI_REALTIME'].includes(String(fact.interfaceProtocol));
  return capabilityType === 'MODEL' || fact != null;
}

export function recordedMeasurement(usage: unknown) {
  const fields = object(object(usage)?.measurements);
  if (!fields) return;
  const units: [string, string][] = [
    ['vectors', '条向量'], ['rankedDocuments', '条结果'], ['audioMs', 'ms 音频'],
    ['characters', '字'], ['images', '张图'], ['completedResponses', '次回复'], ['requests', '次'],
  ];
  for (const [field, unit] of units) {
    const value = nonNegative(fields[field]);
    if (value !== undefined) return { value, unit };
  }
}

export function reportedChatUsage(value: unknown) {
  const usage = object(value);
  const reported = counts(usage?.prompt_tokens, usage?.completion_tokens, usage?.total_tokens);
  const reasoning = nonNegative(object(usage?.completion_tokens_details)?.reasoning_tokens);
  if (reported && reasoning !== undefined && Number.isSafeInteger(reasoning) && reasoning <= reported.outputTokens) {
    reported.reasoningTokens = reasoning;
  }
  return reported;
}

export function recordedTiming(metadata: unknown, usage: unknown): CallTiming {
  const timing = object(metadata);
  const measured = object(usage);
  const durationMs = nonNegative(timing?.durationMs);
  const firstBodyMs = nonNegative(timing?.firstBodyMs);
  const outputStart = nonNegative(timing?.firstOutputMs);
  const firstOutputMs = durationMs !== undefined && outputStart !== undefined && outputStart <= durationMs ? outputStart : undefined;
  const outputSpanMs = nonNegative(timing?.outputSpanMs);
  return {
    durationMs,
    firstBodyMs: durationMs !== undefined && firstBodyMs !== undefined && firstBodyMs <= durationMs ? firstBodyMs : undefined,
    firstOutputMs,
    outputSpanMs: durationMs !== undefined && firstOutputMs !== undefined && outputSpanMs !== undefined
      && firstOutputMs + outputSpanMs <= durationMs ? outputSpanMs : undefined,
    responseBytes: nonNegative(timing?.responseBytes),
    usage: measured?.state === 'MEASURED' ? counts(measured.inputTokens, measured.outputTokens, measured.totalTokens) : undefined,
  };
}

export function postFirstTokenRate(timing: CallTiming) {
  return timing.usage && timing.usage.outputTokens > 1 && timing.outputSpanMs !== undefined && timing.outputSpanMs >= 1
    ? (timing.usage.outputTokens - 1) * 1000 / timing.outputSpanMs : undefined;
}

const decimals = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 1 });
export const formatMilliseconds = (ms: number) => ms < 1000 ? decimals.format(ms) + ' ms' : decimals.format(ms / 1000) + ' s';
export const formatTokenRate = (rate: number) => decimals.format(rate) + ' Token/s';
export function formatResponseSize(bytes: number) {
  if (bytes < 1024) return decimals.format(bytes) + ' B';
  if (bytes < 1024 ** 2) return decimals.format(bytes / 1024) + ' KiB';
  return decimals.format(bytes / 1024 ** 2) + ' MiB';
}
