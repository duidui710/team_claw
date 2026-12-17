<script setup lang="ts">
import { missingCallCostLabel } from '../callCost';
import { computed, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { api, ApiError, errorMessage } from '../api';
import { useRemote } from '../useRemote';
import Status from '../components/Status.vue';
import RemoteState from '../components/RemoteState.vue';
import CallBodyView from '../components/CallBodyView.vue';
import PerformanceFacts from '../components/PerformanceFacts.vue';
import { hasModelStream, recordedTiming } from '../callPerformance';

type Call = {
  status: string; captureState: string; source: string; startedAt: string; finishedAt?: string;
  applicationName?: string; applicationId?: string; capabilityName?: string; capabilityId?: string;
  interfaceName?: string; interfaceId?: string; capabilityType?: string; httpStatus?: number; usage?: unknown;
  metadata?: unknown; sessionKey?: string;
};
type Usage = {
  state?: string; inputTokens?: number | null; outputTokens?: number | null; totalTokens?: number | null;
  cachedInputTokens?: number | null; uncachedInputTokens?: number | null;
  interfaceProtocol?: string; measurements?: Record<string,number>;
};
const measurementLabels: Record<string,string>={
  requests:'请求次数',requestBytes:'请求字节',responseBytes:'响应字节',durationMs:'耗时（ms）',
  vectors:'向量数量',dimensions:'向量维度',rankedDocuments:'返回文档',reportedTokens:'上游 Token',
  searchUnits:'搜索计量单位',audioMs:'音频时长（ms）',characters:'输入字符',images:'输出图片',
  connections:'实时连接',responseEvents:'响应事件',completedResponses:'完成的回复',
};
type Cost = {
  state: string; estimateState?: string; calculationVersion: number; currency?: string;
  amount?: number | null; estimateAmount?: number | null; priceVersionId?: string; calculatedAt?: string;
};
const route = useRoute(), router = useRouter(), id = computed(() => String(route.params.id));
const contentRefresh = ref(0);
const missingRecord = ref(false);
let recordTimer: ReturnType<typeof setTimeout> | undefined, recordDeadline = 0;
let alive = true;
const r = useRemote(async signal => {
  let call: Call;
  try {
    call = await api<Call>('/calls/' + id.value, { signal });
    missingRecord.value = false;
  } catch (error) {
    if (!signal.aborted) missingRecord.value = error instanceof ApiError && error.status === 404;
    throw error;
  }
  if (call.captureState === 'NOT_REQUESTED') return { call, costs: [] as Cost[], costsError: '' };
  try {
    const costs = await api<{ items: Cost[] }>('/calls/' + id.value + '/costs', { signal });
    return { call, costs: costs.items, costsError: '' };
  } catch (error) {
    if (signal.aborted) throw error;
    return { call, costs: [] as Cost[], costsError: errorMessage(error) };
  }
}, { retainData: true });
const call = computed(() => r.data.value?.call);
const costs = computed(() => r.data.value?.costs || []);
const cost = computed(() => costs.value[0]);
const metadataOnly = computed(() => call.value?.captureState === 'NOT_REQUESTED');
const mcp = computed(() => {
  let meta = call.value?.metadata;
  if (typeof meta === 'string') { try { meta = JSON.parse(meta); } catch { return null; } }
  if (!meta || typeof meta !== 'object') return null;
  const { mcpTool, mcpOutcome } = meta as { mcpTool?: string; mcpOutcome?: string };
  const labels: Record<string, string> = { RESULT:'成功', TOOL_ERROR:'工具执行失败', RPC_ERROR:'协议错误', CANCELLED:'已取消', INCOMPLETE:'未完整结束' };
  return mcpTool && mcpOutcome ? { tool:mcpTool, outcome:labels[mcpOutcome] || '未确认' } : null;
});
const trial = computed(() => call.value?.source === 'TRIAL');
const watchedModel = computed(() => call.value?.capabilityType === 'MODEL' || call.value?.usage != null);
const modelStream = computed(() => hasModelStream(call.value?.capabilityType, call.value?.usage));
const gatewayTiming = computed(() => recordedTiming(call.value?.metadata, call.value?.usage));
const sessionAnchor = computed(() => typeof route.query.session === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(route.query.session)
  ? route.query.session : call.value?.sessionKey ? id.value : undefined);
const showTrialSession = computed(() => trial.value && modelStream.value && !!call.value?.sessionKey && !route.query.session);
watch(showTrialSession, value => {
  if (value) void router.replace({ path: '/calls/' + id.value + '/session', query: route.query });
});
const usage = computed<Usage | undefined>(() => {
  const value = call.value?.usage;
  try {
    const entry = typeof value === 'string' ? JSON.parse(value) : value;
    if (entry && typeof entry === 'object') return entry;
  } catch { /* Leave unreadable facts pending. */ }
  return undefined;
});
const hasKvSplit = computed(() => usage.value?.cachedInputTokens != null && usage.value?.uncachedInputTokens != null);
const costState = computed(() => trial.value ? cost.value?.estimateState : cost.value?.state);
const amount = computed(() => trial.value ? cost.value?.estimateAmount : cost.value?.amount);
const calculating = computed(() => !!call.value && (!call.value.finishedAt || (watchedModel.value && !cost.value)));
const waitingRecord = computed(() => missingRecord.value && Date.now() < recordDeadline);

async function loadRecord() {
  clearTimeout(recordTimer);
  const scope = id.value;
  await r.load();
  if (!alive || scope !== id.value || Date.now() >= recordDeadline) return;
  if (waitingRecord.value || calculating.value || (watchedModel.value && !usage.value))
    recordTimer = setTimeout(loadRecord, 1500);
}
function refreshRecord() {
  contentRefresh.value++;
  recordDeadline = Date.now() + 45000;
  void loadRecord();
}
watch(id, () => {
  r.data.value = undefined;
  missingRecord.value = false;
  recordDeadline = route.query.receipt === '1' ? Date.now() + 45000 : 0;
  void loadRecord();
}, { immediate: true });

const time = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
});
const tokens = new Intl.NumberFormat('zh-CN');
function formatTime(value?: string) {
  const date = value ? new Date(value) : undefined;
  return date && !Number.isNaN(date.getTime()) ? time.format(date) : '—';
}
function formatTokens(value?: number | null) {
  return value == null ? '—' : tokens.format(value);
}
function formatCost(value: number, currency?: string) {
  if (!currency) return String(value);
  return new Intl.NumberFormat('zh-CN', { style: 'currency', currency, minimumFractionDigits: 2, maximumFractionDigits: 8 }).format(value);
}
onUnmounted(() => {
  alive = false;
  clearTimeout(recordTimer);
});
</script>

<template>
  <RouterLink :to="{path:'/observations',query:route.query}" class="breadcrumb">← 返回调用与用量</RouterLink>
  <p v-if="waitingRecord" class="notice" role="status">正在等待本次调用入库，页面会自动刷新。</p>
  <RemoteState :loading="!call && r.loading.value" :error="!call && !waitingRecord ? r.error.value : ''" @retry="refreshRecord">
    <template v-if="call && !showTrialSession">
      <div class="head">
        <div><h1>调用详情</h1><p class="muted call-id">{{ id }}</p></div>
        <div class="call-header-actions">
          <RouterLink v-if="sessionAnchor" class="button" :to="{path:'/calls/'+sessionAnchor+'/session',query:{...route.query,session:undefined}}">查看会话调用</RouterLink>
          <button :disabled="r.loading.value" @click="refreshRecord">刷新记录</button>
        </div>
      </div>
      <section class="panel">
        <div class="tags"><Status :value="call.status"/><Status :value="call.captureState"/><span class="tag">{{ trial ? '网页试用' : metadataOnly ? '网关调用' : '应用调用' }}</span></div>
        <dl class="call-summary">
          <div><dt>能力</dt><dd>{{ call.capabilityName || call.capabilityId || '未关联能力' }}</dd></div>
          <div><dt>接口</dt><dd>{{ call.interfaceName || (call.interfaceId ? '已关联接口' : '未关联接口') }}</dd></div>
          <div><dt>应用</dt><dd>{{ trial ? '网页试用' : call.applicationName || call.applicationId || '未关联应用' }}</dd></div>
          <div v-if="mcp"><dt>MCP 工具</dt><dd>{{ mcp.tool }}</dd></div>
          <div v-if="mcp"><dt>工具结果</dt><dd>{{ mcp.outcome }}</dd></div>
          <div><dt>HTTP 状态</dt><dd>{{ call.httpStatus || '未确认' }}</dd></div>
          <div><dt>开始时间（北京时间）</dt><dd>{{ formatTime(call.startedAt) }}</dd></div>
        </dl>
        <div class="call-timing">
          <PerformanceFacts v-if="gatewayTiming.durationMs!==undefined || gatewayTiming.responseBytes!==undefined"
            :timing="gatewayTiming" :model="modelStream" :complete="call.status==='SUCCEEDED'" />
          <p v-else class="muted small">这条记录未采集网关耗时。</p>
        </div>
      </section>
      <section class="panel">
        <h2>用量与费用</h2>
        <div class="usage-cost">
          <div>
            <h3>调用用量</h3>
            <dl v-if="usage?.measurements" class="token-metrics">
              <div v-for="(value,key) in usage.measurements" :key="key">
                <dt>{{measurementLabels[key]||key}}</dt><dd>{{formatTokens(value)}}</dd>
              </div>
            </dl>
            <dl v-if="usage?.state === 'MEASURED' && usage.totalTokens!=null" class="token-metrics">
              <div><dt>输入 Token</dt><dd>{{ formatTokens(usage.inputTokens) }}</dd></div>
              <div><dt>输出 Token</dt><dd>{{ formatTokens(usage.outputTokens) }}</dd></div>
              <div><dt>总 Token</dt><dd>{{ formatTokens(usage.totalTokens) }}</dd></div>
            </dl>
            <div v-if="usage?.state === 'MEASURED' && !usage.measurements" class="kv-usage">
              <h4>KV 缓存 <span v-if="!hasKvSplit" class="muted">上游未上报</span></h4>
              <dl>
                <div><dt>命中输入</dt><dd>{{ formatTokens(usage.cachedInputTokens) }}<span v-if="hasKvSplit"> Token</span></dd></div>
                <div><dt>未命中输入</dt><dd>{{ formatTokens(usage.uncachedInputTokens) }}<span v-if="hasKvSplit"> Token</span></dd></div>
              </dl>
              <p v-if="!hasKvSplit" class="small muted">上游已返回输入总量，缓存命中数未知。</p>
            </div>
            <p v-else-if="usage?.state === 'MODEL_NOT_CALLED'">响应缓存命中，本次未调用模型。</p>
            <p v-else-if="!usage?.measurements" class="muted">{{ calculating ? '正在汇总本次调用的用量。' : watchedModel ? '本次响应未提供可确认的 Token 用量。' : '本次调用暂无用量记录。' }}</p>
          </div>
          <div>
            <h3>{{ trial ? '试用估算' : '正式费用' }}</h3>
            <p v-if="metadataOnly" class="muted">基础记录不参与费用核算。</p>
            <p v-else-if="amount != null" class="cost-amount">{{ formatCost(amount, cost?.currency) }}</p>
            <p v-else-if="r.data.value?.costsError" class="error" role="alert">{{ r.data.value.costsError }}</p>
            <p v-else-if="costState === 'PENDING_PRICE'" class="muted">调用开始时没有生效的价格版本。</p>
            <p v-else-if="costState === 'PENDING_USAGE'" class="muted">需取得实际 Token 用量后核算。</p>
            <p v-else-if="costState === 'PENDING_CACHE_USAGE'" class="muted">此价格区分 KV 缓存与普通输入，等待上游提供缓存用量。</p>
            <p v-else-if="costState"><Status :value="costState"/></p>
            <p v-else class="muted">{{ missingCallCostLabel(call) }}。</p>
            <p v-if="trial" class="small muted">试用与应用账单分开统计。</p>
            <p v-if="costState === 'PENDING_PRICE' && watchedModel" class="small muted">可在能力管理的「价格版本」中为后续调用设置单价。</p>
          </div>
        </div>
        <details v-if="cost" class="cost-history">
          <summary>核算记录</summary>
          <div v-for="item in costs" :key="item.calculationVersion" class="cost-row">
            <span>版本 {{ item.calculationVersion }}</span>
            <Status :value="trial ? item.estimateState : item.state" />
            <span v-if="(trial ? item.estimateAmount : item.amount) != null">{{ formatCost((trial ? item.estimateAmount : item.amount)!, item.currency) }}</span>
            <span class="muted">{{ formatTime(item.calculatedAt) }}</span>
          </div>
        </details>
      </section>
      <section v-if="metadataOnly" class="panel"><h2>调用正文</h2><p class="muted">该接口仅记录调用信息，未启用正文归档。</p></section>
      <CallBodyView v-else :key="id + ':' + contentRefresh" :call-id="id" :model-chat="watchedModel" :trial-turn="trial && modelStream"
        :finished="!!call.finishedAt" :capture-state="call.captureState" />
    </template>
  </RemoteState>
</template>

<style scoped>
.call-id { overflow-wrap: anywhere; margin-bottom: 0; font:12px/1.6 var(--font-mono); }
.call-header-actions { display: flex; flex-wrap: wrap; gap: 8px; justify-content: end; }
.call-summary { display: grid; grid-template-columns: repeat(auto-fit,minmax(170px,1fr)); gap: 14px; margin: 18px 0 0; }
.call-timing { margin-top: 13px; border-top: 1px solid var(--line); }
.call-timing p { margin: 10px 0 0; }
.call-summary dt, .token-metrics dt { font-size: 13px; color: var(--muted); }
.call-summary dd, .token-metrics dd { margin: 4px 0 0; overflow-wrap: anywhere; }
.usage-cost { display: grid; grid-template-columns: 1.1fr 1fr; gap: 22px; }
.usage-cost > div + div { border-left: 1px solid var(--line); padding-left: 22px; }
.token-metrics { display: flex; flex-wrap: wrap; gap: 12px 28px; margin: 0 0 10px; }
.token-metrics dd, .cost-amount { font-size: 23px; font-weight: 640; font-variant-numeric: tabular-nums; }
.kv-usage { border-top: 1px solid var(--line); margin-top: 12px; padding-top: 10px; }
.kv-usage h4 { display: flex; align-items: baseline; flex-wrap: wrap; gap: 10px; margin: 0 0 7px; font-size: 13px; }
.kv-usage h4 span { font-weight: 400; }
.kv-usage dl { display: flex; flex-wrap: wrap; gap: 10px 28px; margin: 0; }
.kv-usage dt { color: var(--muted); font-size: 12px; }
.kv-usage dd { margin: 2px 0 0; font-weight: 600; font-variant-numeric: tabular-nums; }
.kv-usage dd span { font-size: 12px; font-weight: 400; }
.kv-usage p { margin: 6px 0 0; }
.cost-amount { margin: 0 0 6px; }
.cost-history { border-top: 1px solid var(--line); margin-top: 12px; padding-top: 10px; }
.cost-row { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; padding: 6px 0; }
@media (max-width: 720px) {
  .usage-cost { grid-template-columns: 1fr; gap: 12px; }
  .usage-cost > div + div { border-left: 0; border-top: 1px solid var(--line); padding: 12px 0 0; }
}
</style>
