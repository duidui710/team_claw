<script setup lang="ts">
import { computed, onUnmounted, ref, shallowReactive, watch } from 'vue';
import { useRoute } from 'vue-router';
import { api, ApiError, errorMessage, query, type Page } from '../api';
import { clientArchiveSides, readArchiveChunks, readClientArchive } from '../callArchive';
import { currentTrialMessages, newSessionMessages, previewCallContent, readRecordedDialogue, type CallMessage } from '../callContent';
import { recordedTiming } from '../callPerformance';
import { archiveWaitUntil, missingArchiveNote } from '../sessionArchiveState';
import { useRemote } from '../useRemote';
import CallDialogue from '../components/CallDialogue.vue';
import PerformanceFacts from '../components/PerformanceFacts.vue';
import RemoteState from '../components/RemoteState.vue';
import Status from '../components/Status.vue';

type SessionCall = {
  callId: string; sessionKey?: string; applicationId?: string; applicationName?: string; archivePending?: boolean;
  source: string; interfaceId: string; capabilityName?: string; capabilityType?: string; startedAt: string;
  status: string; finishedAt?: string; httpStatus?: number; usage?: unknown; performance?: unknown;
  captureState?: string;
  costState?: string; costAmount?: number | string | null;
  estimateState?: string; estimateAmount?: number | string | null; currency?: string | null;
};
type RoundContent = {
  messages?: CallMessage[];
  parts?: { title: string; text: string }[];
  note?: string;
  bodyMissing?: boolean;
};

const route = useRoute();
const anchorId = computed(() => String(route.params.id));
const view = computed(() => ['used', 'provided', 'all'].includes(String(route.query.view)) ? String(route.query.view) : undefined);
const isReceipt = computed(() => route.query.receipt === '1');
const expectedCalls = computed(() => Math.min(100, Math.max(1, Number(route.query.rounds) || 1)));
const r = useRemote(async signal => {
  const find = (params: Record<string, unknown>) => api<Page<SessionCall>>('/calls/page?' + query(params), {
    signal: AbortSignal.any([signal, AbortSignal.timeout(30000)]),
  });
  const found = await find({ callId: anchorId.value, view: view.value, limit: 1 });
  const anchor = found.items[0];
  if (!anchor?.sessionKey) return { anchor, calls: undefined };
  const filters = {
    sessionKey: anchor.sessionKey, applicationId: anchor.applicationId, source: anchor.source,
    interfaceId: anchor.interfaceId, view: view.value, limit: 100,
  };
  const calls = new Map<string, SessionCall>();
  const cursors = new Set<string>();
  let cursor: string | undefined;
  do {
    const page = await find({ ...filters, cursor });
    for (const item of page.items) calls.set(item.callId, item);
    if (page.hasMore && (!page.nextCursor || cursors.has(page.nextCursor))) {
      throw new Error('会话记录未读取完整，请重新加载。');
    }
    cursor = page.hasMore ? page.nextCursor! : undefined;
    if (cursor) cursors.add(cursor);
  } while (cursor);
  return { anchor, calls: [...calls.values()].reverse() };
}, { retainData: true });

const result = r.data;
const trial = computed(() => result.value?.anchor?.source === 'TRIAL');
const rows = computed(() => (result.value?.calls ?? []).map(call => {
  const value = trial.value ? call.estimateAmount : call.costAmount;
  const amount = value == null ? undefined : Number(value);
  return {
    call,
    model: call.capabilityType === 'MODEL' || call.usage != null,
    timing: recordedTiming(call.performance, call.usage),
    costState: trial.value ? call.estimateState : call.costState,
    amount: Number.isFinite(amount) ? amount : undefined,
  };
}));
const modelSession = computed(() => rows.value.some(row => row.model));
const totals = computed(() => {
  let measured = 0, input = 0, output = 0, total = 0;
  let pending = 0;
  const costs = new Map<string, number>();
  for (const row of rows.value) {
    const usage = row.timing.usage;
    if (usage) {
      measured++;
      input += usage.inputTokens;
      output += usage.outputTokens;
      total += usage.totalTokens;
    }
    if (row.amount !== undefined && (row.call.currency || row.amount === 0)) {
      // An unpriced response-cache hit can have a confirmed amount of zero with no currency.
      const currency = row.call.currency || '';
      costs.set(currency, (costs.get(currency) ?? 0) + row.amount);
    } else if (row.costState !== 'DISABLED' && row.model) {
      pending++;
    }
  }
  if (costs.size > 1) costs.delete('');
  return { measured, input, output, total, pending, costs: [...costs] };
});
const noEffectivePrice = computed(() => rows.value.length > 0 && rows.value.every(row => row.costState === 'PENDING_PRICE'));

const dateTime = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
});
const tokens = new Intl.NumberFormat('zh-CN');
const amounts = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 8 });
function started(value: string) {
  return Number.isNaN(Date.parse(value)) ? '—' : dateTime.format(new Date(value));
}
function money(amount: number, currency?: string | null) {
  return [currency, amounts.format(amount)].filter(Boolean).join(' ');
}

const contents = shallowReactive(new Map<string, RoundContent>());
const reading = ref(false);
const waitingForArchive = ref(false);
let controller: AbortController | undefined;
let archiveTimer: ReturnType<typeof setTimeout> | undefined;
const receiptDeadline = ref(0);
let pollDelay = 2000;
const archiveNow = ref(Date.now());
const receiptWaiting = computed(() => !result.value?.calls || result.value.calls.length < expectedCalls.value);
const archiveDeadline = computed(() => (result.value?.calls ?? []).reduce(
  (deadline, call) => Math.max(deadline, archiveWaitUntil(call, receiptDeadline.value)),
  receiptWaiting.value ? receiptDeadline.value : 0,
));

const visibleRounds = computed(() => rows.value.flatMap(row => {
  const content = contents.get(row.call.callId);
  if (!content) return [];
  const waiting = archiveNow.value < archiveWaitUntil(row.call, receiptDeadline.value);
  const note = content.bodyMissing ? missingArchiveNote(row.call, waiting)
    : waiting ? '本轮内容正在归档。' : content.note;
  return [{ ...row, content, note }];
}));
let loadSequence = 0;

async function readRound(call: SessionCall, model: boolean, previous: CallMessage[], signal: AbortSignal): Promise<RoundContent> {
  const { bodies, inline } = await readClientArchive(call.callId, signal);
  const messages: CallMessage[] = [];
  const parts: { title: string; text: string }[] = [];
  let readableSides = 0;
  let partial = call.captureState === 'PARTIAL' || call.captureState === 'TRUNCATED';
  for (const side of clientArchiveSides) {
    const body = bodies.find(item => item.part.location === side.location);
    if (!body?.part.chunkCount || body.part.kind !== 'BODY') continue;
    const { mediaType, byteCount, chunkCount } = body.part;
    if (!model && (byteCount == null || byteCount > 65536 || !/^(?:text\/|[^;]+[+/](?:json|xml)(?:;|$))/i.test(mediaType))) continue;
    try {
      await readArchiveChunks(call.callId, body, chunkCount, signal);
    } catch (error) {
      if (!(error instanceof ApiError && error.code === 'CHUNK_MISSING')) throw error;
      partial = true;
    }
    if (signal.aborted) return {};
    if (model) {
      // A recovered prefix can contain an entire, strictly parseable JSON request.
      // This does not make the round complete: keep the PARTIAL indicator below.
      const recorded = readRecordedDialogue(body.text, mediaType, body.read === chunkCount);
      if (recorded.length) readableSides++;
      if (body.part.state === 'PARTIAL' || body.read < chunkCount) partial = true;
      const added = side.location === 'REQUEST_CLIENT'
        ? call.source === 'TRIAL' ? currentTrialMessages(recorded) : newSessionMessages(previous, recorded)
        : recorded;
      for (const message of added) messages.push(message);
    } else {
      const text = previewCallContent(body.text, mediaType, body.part.state === 'COMPLETE' && body.read === chunkCount).formatted;
      if (text?.trim()) parts.push({ title: side.title, text });
    }
  }
  if (call.captureState === 'PERSISTED_PREFIX') {
    const note = '已归档收到的片段，本轮结束状态尚未确认。';
    return model ? { messages, note } : { parts, note };
  }
  if (model) {
    const note = readableSides === 2 && !partial ? undefined
      : readableSides ? '本轮对话仅读取到部分内容。' : '本轮暂无可读对话。';
    return { messages, note };
  }
  if (partial || inline !== undefined || bodies.length > parts.length) return { parts, note: '更多内容见本次调用记录。' };
  return parts.length ? { parts } : { note: '本轮暂无可读内容。' };
}

function clearDialogue(keepCompletedTrialRounds = false) {
  controller?.abort();
  controller = undefined;
  reading.value = false;
  if (!keepCompletedTrialRounds) contents.clear();
  else {
    const archived = new Set(rows.value.filter(({ call }) => call.source === 'TRIAL' && call.captureState === 'COMPLETE').map(({ call }) => call.callId));
    for (const [id, content] of contents) if (!archived.has(id) || content.bodyMissing || content.note) contents.delete(id);
  }
}

async function loadDialogue() {
  if (document.hidden || reading.value || !rows.value.length) return;
  const current = new AbortController();
  controller = current;
  reading.value = true;
  const previous: CallMessage[] = [];
  try {
    for (const row of rows.value) {
      const { call, model } = row;
      if (contents.has(call.callId)) continue; // Only proven-complete trial rounds are retained across refreshes.
      try {
        const content = await readRound(call, model, previous, current.signal);
        if (current.signal.aborted) return;
        for (const message of content.messages ?? []) previous.push(message);
        contents.set(call.callId, content);
      } catch (error) {
        if (current.signal.aborted) return;
        contents.set(call.callId, error instanceof ApiError && error.code === 'BODY_MISSING'
          ? { bodyMissing: true } : { note: errorMessage(error) });
      }
    }
  } finally {
    if (controller === current) {
      controller = undefined;
      reading.value = false;
    }
  }
}

function visibilityChanged() {
  if (document.hidden) {
    clearTimeout(archiveTimer);
    clearDialogue();
  } else void loadSession();
}

async function loadSession() {
  clearTimeout(archiveTimer);
  if (document.hidden) return;
  const sequence = ++loadSequence;
  await r.load();
  if (sequence !== loadSequence || document.hidden) return;
  archiveNow.value = Date.now();
  const remaining = archiveDeadline.value - archiveNow.value;
  waitingForArchive.value = !r.error.value && remaining > 0;
  if (waitingForArchive.value) {
    archiveTimer = setTimeout(() => {
      archiveNow.value = Date.now();
      if (archiveNow.value >= archiveDeadline.value) waitingForArchive.value = false;
      else void loadSession();
    }, Math.min(pollDelay, remaining));
    pollDelay = Math.min(pollDelay * 2, 8000);
  }
  if (result.value?.calls && !contents.size) void loadDialogue();
}
function refreshSession() {
  clearDialogue();
  archiveNow.value = Date.now();
  receiptDeadline.value = isReceipt.value ? archiveNow.value + 45000 : 0;
  pollDelay = 2000;
  void loadSession();
}
const dialogueVersion = computed(() => (result.value?.calls ?? [])
  .map(call => [call.callId, call.status, call.captureState, call.archivePending].join(':')).join('|'));
watch(dialogueVersion, () => {
  clearDialogue(true);
  void loadDialogue();
});
watch([anchorId, view, isReceipt, expectedCalls], () => {
  result.value = undefined;
  waitingForArchive.value = false;
  refreshSession();
}, { immediate: true });
document.addEventListener('visibilitychange', visibilityChanged);
onUnmounted(() => {
  loadSequence++;
  clearTimeout(archiveTimer);
  clearDialogue();
  document.removeEventListener('visibilitychange', visibilityChanged);
});
</script>

<template>
  <RouterLink v-if="trial" class="breadcrumb" :to="{ path: '/observations', query: { ...route.query, tab:'records' } }">← 返回调用记录</RouterLink>
  <RouterLink v-else class="breadcrumb" :to="{ path: '/calls/' + anchorId, query: { ...route.query, session:anchorId } }">← 返回调用详情</RouterLink>
  <div class="head">
    <div>
      <h1>会话调用</h1>
      <p v-if="result?.anchor" class="muted">{{ result.anchor.capabilityName || '能力接口' }} · {{ trial ? '网页试用' : result.anchor.applicationName || '应用调用' }}</p>
    </div>
    <button v-if="result?.calls" type="button" :disabled="r.loading.value" @click="refreshSession">刷新记录</button>
  </div>
  <RemoteState :loading="r.loading.value && !result" :error="r.error.value" @retry="refreshSession">
    <p v-if="waitingForArchive" class="notice" role="status">会话记录正在归档，完成后会自动显示。</p>
    <template v-if="result?.calls?.length">
      <section class="panel session-usage">
        <h2>用量与费用</h2>
        <div class="usage-summary">
          <div>
            <h3>会话用量</h3>
            <dl v-if="totals.measured" class="token-metrics">
              <div><dt>输入 Token</dt><dd>{{ tokens.format(totals.input) }}</dd></div>
              <div><dt>输出 Token</dt><dd>{{ tokens.format(totals.output) }}</dd></div>
              <div><dt>总 Token</dt><dd>{{ tokens.format(totals.total) }}</dd></div>
            </dl>
            <p v-if="totals.measured && totals.measured < rows.length" class="muted small">已统计 {{ totals.measured }} 次调用的已确认用量。</p>
            <p v-else-if="!totals.measured" class="muted">{{ modelSession ? '暂无已确认的 Token 用量。' : '本会话无已记录的模型用量。' }}</p>
          </div>
          <div>
            <h3>{{ trial ? '试用估算' : '已核算正式费用' }}</h3>
            <ul v-if="totals.costs.length" class="cost-amounts">
              <li v-for="[currency, amount] in totals.costs" :key="currency">{{ money(amount, currency) }}</li>
            </ul>
            <p v-else-if="noEffectivePrice" class="muted">调用开始时没有生效的价格版本。</p>
            <p v-else class="muted">暂无已核算金额。</p>
            <p v-if="totals.pending && !noEffectivePrice" class="muted small">{{ totals.pending }} 次待核算。</p>
            <p v-if="trial" class="muted small">试用与应用账单分开统计。</p>
          </div>
        </div>
      </section>

      <section class="panel session-dialogue">
        <div class="dialogue-heading">
          <h2>{{ modelSession ? '对话' : '调用内容' }}</h2>
          <span class="muted small">{{ rows.length }} 次调用 · 北京时间</span>
        </div>
        <article v-for="row in visibleRounds" :key="row.call.callId" class="session-turn">
          <CallDialogue v-if="row.content.messages?.length" :messages="row.content.messages" />
          <div v-for="part in row.content.parts" :key="part.title" class="session-part">
            <h3>{{ part.title }}</h3>
            <pre tabindex="0" :aria-label="part.title">{{ part.text }}</pre>
          </div>
          <p v-if="row.note" class="muted small">{{ row.note }}</p>
          <div class="turn-footer">
            <details class="turn-metrics">
              <summary>本轮用量与耗时</summary>
              <div class="turn-details">
                <dl class="turn-facts">
                  <div v-if="row.model">
                    <dt>输入 / 输出 Token</dt>
                    <dd>{{ row.timing.usage ? tokens.format(row.timing.usage.inputTokens) + ' / ' + tokens.format(row.timing.usage.outputTokens) : '未确认' }}</dd>
                  </div>
                  <div>
                    <dt>{{ trial ? '试用估算' : '正式费用' }}</dt>
                    <dd v-if="row.amount !== undefined">{{ money(row.amount, row.call.currency) }}</dd>
                    <dd v-else-if="row.costState"><Status :value="row.costState" /></dd>
                    <dd v-else>暂无记录</dd>
                  </div>
                </dl>
                <PerformanceFacts v-if="row.timing.durationMs !== undefined || row.timing.responseBytes !== undefined"
                  :timing="row.timing" :model="row.model" :complete="row.call.status === 'SUCCEEDED'" />
                <p v-else class="muted small">本轮暂无已采集的耗时。</p>
                <RouterLink :to="{ path: '/calls/' + row.call.callId, query: { ...route.query, session: anchorId } }">查看本轮原文</RouterLink>
              </div>
            </details>
            <div class="turn-meta">
              <Status v-if="row.call.status !== 'SUCCEEDED'" :value="row.call.status" />
              <time class="muted" :datetime="row.call.startedAt">{{ started(row.call.startedAt) }}</time>
            </div>
          </div>
        </article>
        <p v-if="reading" class="muted small" role="status">正在读取{{ modelSession ? '对话' : '内容' }}…</p>
        <button v-else-if="!contents.size" type="button" @click="loadDialogue">读取{{ modelSession ? '对话' : '内容' }}</button>
      </section>
    </template>
    <div v-else-if="result && !waitingForArchive" class="panel empty">
      <p>{{ result.calls ? '当前范围内没有可查看的会话记录。' : result.anchor ? '这次调用没有关联会话。' : '当前范围内找不到这次调用。' }}</p>
      <button v-if="!result.anchor" type="button" @click="refreshSession">重新查询</button>
    </div>
  </RemoteState>
</template>

<style scoped>
.usage-summary { display: grid; grid-template-columns: 1fr 1fr; gap: 24px; }
.usage-summary > div + div { border-left: 1px solid var(--line); padding-left: 24px; }
.usage-summary h3 { margin: 0 0 7px; }
.usage-summary p { margin: 6px 0 0; }
.token-metrics, .turn-facts { display: flex; flex-wrap: wrap; gap: 8px 24px; margin: 0; }
.token-metrics dt, .turn-facts dt { color: var(--muted); font-size: 12px; }
.token-metrics dd, .turn-facts dd { margin: 2px 0 0; font-variant-numeric: tabular-nums; }
.token-metrics dd, .cost-amounts { font-size: 20px; font-weight: 640; }
.cost-amounts { display: flex; flex-wrap: wrap; gap: 4px 16px; list-style: none; margin: 0; padding: 0; }
.dialogue-heading { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; }
.dialogue-heading h2 { margin: 0; }
.session-turn { padding: 14px 0; }
.session-turn + .session-turn { border-top: 1px solid var(--line); }
.session-turn:last-of-type { padding-bottom: 0; }
.session-turn > p { margin: 6px 0; }
.turn-footer { display: flex; align-items: baseline; justify-content: space-between; gap: 16px; margin-top: 6px; }
.turn-meta { display: flex; align-items: center; gap: 8px; font-size: 12px; white-space: nowrap; }
.turn-metrics { flex: 1; min-width: 0; margin: 0; }
.turn-metrics summary { cursor: pointer; width: fit-content; font-size: 13px; }
.turn-details { padding: 10px 12px; margin-top: 8px; background: var(--surface-inset); border-radius: var(--control-radius); }
.turn-details a { display: inline-block; margin-top: 8px; font-size: 13px; }
.session-part + .session-part { margin-top: 10px; }
.session-part h3 { margin: 0 0 6px; font-size: 13px; }
.session-part pre { max-height: 20rem; overflow: auto; margin: 0; padding: 10px 12px; border: 1px solid var(--line); border-radius: var(--control-radius); background: var(--surface-inset); font: 12px/1.65 var(--font-mono); white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
