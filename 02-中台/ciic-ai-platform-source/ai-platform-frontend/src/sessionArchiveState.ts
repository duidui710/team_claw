const trialArchiveWindowMs = 120_000;

type ArchiveStatus = {
  source: string;
  status: string;
  captureState?: string;
  archivePending?: boolean;
  startedAt: string;
  finishedAt?: string;
};

export function archiveWaitUntil(call: ArchiveStatus, receiptDeadline: number): number {
  const capture = call.captureState;
  if (capture === 'COMPLETE' || capture === 'EXPIRED' || capture === 'NOT_REQUESTED') return 0;
  const pending = call.status === 'IN_PROGRESS' || capture === 'PENDING' ||
    (call.archivePending ?? capture === 'PARTIAL');
  const trial = call.source === 'TRIAL' && (pending || capture === 'MISSING');
  // The transport can finish before the collector has even sent START. The
  // MISSING placeholder and archivePending=false therefore do not settle it.
  const transportTime = trial ? Date.parse(call.finishedAt ?? call.startedAt) : NaN;
  const recentTrialDeadline = Number.isFinite(transportTime) ? transportTime + trialArchiveWindowMs : 0;
  return Math.max(recentTrialDeadline, pending || trial ? receiptDeadline : 0);
}

export function missingArchiveNote(call: ArchiveStatus, waiting: boolean): string {
  if (waiting) return '本轮内容正在归档。';
  if (call.captureState === 'EXPIRED') return '本轮正文已超过保留期限。';
  if (call.captureState === 'NOT_REQUESTED') return '本轮未启用正文采集。';
  if (call.captureState === 'PARTIAL' || call.captureState === 'TRUNCATED' || call.captureState === 'PERSISTED_PREFIX') {
    return '本轮正文未完整归档，暂无可读内容。';
  }
  return '暂未读到本轮正文，可刷新记录重试。';
}
