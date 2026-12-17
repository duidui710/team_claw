import { api, ApiError } from './api';

export const clientArchiveSides = [
  { location: 'REQUEST_CLIENT', title: '请求', filename: 'request' },
  { location: 'RESPONSE_CLIENT', title: '响应', filename: 'response' },
] as const;

type ArchivePart = {
  contentId: string;
  location: string;
  kind: string;
  byteCount: number | null;
  chunkCount: number | null;
  mediaType: string;
  state?: string;
};

export type ArchiveBody = { part: ArchivePart; text: string; read: number; decoder: TextDecoder };
type ArchiveChunk = { contentId: string; sequence: number; dataBase64: string; sha256: string };
let supportsChunkRanges = true;

export function modelDialoguePart(part: ArchivePart) {
  return part.kind === 'BODY' && /^(text\/event-stream|[^;]+[+/]json)(;|$)/i.test(part.mediaType);
}

function archive<T>(callId: string, path: string, signal: AbortSignal) {
  return api<T>('/calls/' + encodeURIComponent(callId) + path, { signal: AbortSignal.any([signal, AbortSignal.timeout(30000)]) });
}

export async function readClientArchive(callId: string, signal: AbortSignal): Promise<{ bodies: ArchiveBody[]; inline?: unknown }> {
  const result = await archive<{ parts?: ArchivePart[] }>(callId, '/body', signal);
  const parts = result?.parts;
  if (!Array.isArray(parts)) return { bodies: [], inline: result };
  const bodies = clientArchiveSides.flatMap(side => {
    const part = parts.find(item => item.location === side.location && item.kind === 'BODY') ??
      parts.find(item => item.location === side.location);
    return part ? [{ part, text: '', read: 0, decoder: new TextDecoder() }] : [];
  });
  return { bodies };
}

async function verifyChunk(chunk: ArchiveChunk, part: ArchivePart, sequence: number) {
  if (chunk.contentId !== part.contentId || chunk.sequence !== sequence) throw new Error('原文分块顺序有误，请重新读取。');
  const bytes = Uint8Array.from(atob(chunk.dataBase64), character => character.charCodeAt(0));
  const hash = await crypto.subtle.digest('SHA-256', bytes);
  const digest = [...new Uint8Array(hash)].map(byte => byte.toString(16).padStart(2, '0')).join('');
  if (digest !== chunk.sha256) throw new Error('原文校验失败，请重新读取。');
  return bytes;
}

export async function verifiedArchiveBatch(callId: string, part: ArchivePart, start: number, count: number, signal: AbortSignal) {
  const path = '/contents/' + encodeURIComponent(part.contentId) + '/chunks';
  const limit = Math.min(count, 64);
  let chunks: ArchiveChunk[] | undefined;
  if (supportsChunkRanges) {
    try {
      chunks = await archive<ArchiveChunk[]>(callId, path + '?start=' + start + '&limit=' + limit, signal);
    } catch (error) {
      if (!(error instanceof ApiError && error.code === 'NOT_FOUND')) throw error;
      const first = await archive<ArchiveChunk>(callId, path + '/' + start, signal);
      supportsChunkRanges = false;
      chunks = [first];
    }
  } else {
    const available = await Promise.allSettled(Array.from({ length: Math.min(count, 4) }, (_, offset) =>
      archive<ArchiveChunk>(callId, path + '/' + (start + offset), signal)));
    chunks = [];
    for (const result of available) {
      if (result.status === 'fulfilled') chunks.push(result.value);
      else if (chunks.length && result.reason instanceof ApiError && result.reason.code === 'CHUNK_MISSING') break;
      else throw result.reason;
    }
  }
  if (!Array.isArray(chunks) || chunks.length === 0 || chunks.length > limit) throw new Error('原文分块不完整，请重新读取。');
  return Promise.all(chunks.map((chunk, offset) => verifyChunk(chunk, part, start + offset)));
}

export async function readArchiveChunks(callId: string, body: ArchiveBody, count: number, signal: AbortSignal) {
  const chunks = body.part.chunkCount ?? 0;
  const end = Math.min(chunks, body.read + count);
  while (body.read < end && !signal.aborted) {
    const start = body.read;
    const bytes = await verifiedArchiveBatch(callId, body.part, start, end - start, signal);
    if (signal.aborted) return;
    body.text += bytes.map((part, offset) => body.decoder.decode(part, { stream: start + offset + 1 < chunks })).join('');
    body.read += bytes.length;
  }
}
