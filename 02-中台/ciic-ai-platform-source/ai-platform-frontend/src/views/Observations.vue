<script setup lang="ts">
import { missingCallCostLabel } from '../callCost';
import {ref,computed,onScopeDispose} from 'vue';import {useRoute} from 'vue-router';import CapabilityFilter from '../components/CapabilityFilter.vue';import {api,ApiError,query,errorMessage,type Page} from '../api';import {isAdmin,notify} from '../state';import {useRemote} from '../useRemote';import RemoteState from '../components/RemoteState.vue';import Status from '../components/Status.vue';import TrendChart from '../components/TrendChart.vue';
import PerformanceFacts from '../components/PerformanceFacts.vue';
import { hasModelStream, recordedMeasurement, recordedTiming } from '../callPerformance';
const route=useRoute(),view=ref(['used','provided','all'].includes(String(route.query.view))?String(route.query.view):'used'),tab=ref(String(route.query.tab||'overview')),range=ref(['1','7','14','30'].includes(String(route.query.range))?String(route.query.range):'7'),app=ref(String(route.query.applicationId||'')),cap=ref(String(route.query.capabilityId||'')),source=ref(String(route.query.source||'')),currency=ref('CNY'),apps=ref<any[]>([]),records=ref<Page>(),recordsError=ref(''),recordLoading=ref(false),selectedBucket=ref<any>();
const moreError = ref(''), loadingMore = ref(false);
let recordRequest: AbortController | undefined;
function clearRecords() {
  recordRequest?.abort();
  recordRequest = undefined;
  records.value = undefined;
  recordsError.value = '';
  moreError.value = '';
  recordLoading.value = false;
  loadingMore.value = false;
}
onScopeDispose(() => recordRequest?.abort());
function bounds(){const now=new Date(),end=new Date(now),start=new Date(now);start.setDate(start.getDate()-Number(range.value));return{startedFrom:start.toISOString(),startedBefore:end.toISOString()}}
function filterSnapshot(){return {view:view.value,applicationId:app.value,capabilityId:cap.value,source:source.value,...bounds()}}
const applied=ref(filterSnapshot()),appliedRange=ref(range.value);
const date=new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hourCycle:'h23'});
const formatTime=(value:string)=>Number.isNaN(Date.parse(value))?value:date.format(new Date(value));
const r=useRemote(signal=>api('/observability/calls/trends?'+query({...applied.value,granularity:appliedRange.value==='1'?'hour':'day',timezone:'Asia/Shanghai',currency:currency.value}),{signal}));
const summary=computed(()=>r.data.value?.summary);
async function load(){
 applied.value=filterSnapshot();appliedRange.value=range.value;
 const scope=applied.value;
 selectedBucket.value=undefined;clearRecords();
 await r.load();
 if(applied.value!==scope)return;
 if(r.data.value&&scope.view==='provided')apps.value=r.data.value.consumers.filter((x:any)=>x.applicationId);
 if(tab.value==='records'||tab.value==='cost')await loadRecords();
}
const initializing = ref(true);
async function init(){
 initializing.value=true;
 try {
   try{apps.value=await api<any[]>('/applications')}catch(e){notify(errorMessage(e))}
   const pending=load();
   initializing.value=false;
   await pending;
 } finally {initializing.value=false}
}
init();
const supportsGroupedRecords = ref(true);
function modelTrialSession(call: { source?: string; capabilityType?: string; sessionKey?: string }) {
  return call.source === 'TRIAL' && call.capabilityType === 'MODEL' && !!call.sessionKey;
}
function groupLoadedSessions(items: Page['items']) {
  const sessions = new Map<string, Page['items'][number]>();
  return items.filter(call => {
    if (!modelTrialSession(call)) return true;
    const first = sessions.get(call.sessionKey);
    if (first) {
      first.sessionCallCount += call.sessionCallCount ?? 1;
      return false;
    }
    call.sessionCallCount ??= 1;
    sessions.set(call.sessionKey, call);
    return true;
  });
}
async function loadRecords(more = false) {
  const previous = more ? records.value : undefined;
  const cursor = previous?.nextCursor;
  if (more && (!previous?.hasMore || !cursor || loadingMore.value || recordLoading.value)) return;
  if (!more) clearRecords();
  const request = recordRequest = new AbortController();
  const group = tab.value === 'records';
  if (more) {
    loadingMore.value = true;
    moreError.value = '';
  } else recordLoading.value = true;
  const params = {
    ...applied.value, ...selectedBucket.value && {
      startedFrom: selectedBucket.value.startedFrom, startedBefore: selectedBucket.value.startedBefore,
    },
    cursor, limit: 25,
  };
  const fetchPage = (grouped: boolean) => api<Page>('/calls/page?' + query({ ...params, group: grouped ? 'trialSessions' : undefined }), { signal: request.signal });
  const current = () => recordRequest === request && !request.signal.aborted;
  try {
    let result: Page;
    try {
      result = await fetchPage(group && supportsGroupedRecords.value);
    } catch (error) {
      if (!current() || !group || more || !supportsGroupedRecords.value || !(error instanceof ApiError && error.code === 'INVALID_QUERY')) throw error;
      result = await fetchPage(false);
      if (!current()) return;
      supportsGroupedRecords.value = false;
    }
    if (!current()) return;
    const items = [...(previous?.items ?? []), ...result.items];
    records.value = { ...result, items: group && !supportsGroupedRecords.value ? groupLoadedSessions(items) : items };
  } catch (error) {
    if (current()) {
      if (more) moreError.value = errorMessage(error);
      else recordsError.value = errorMessage(error);
    }
  } finally {
    if (current()) {
      recordRequest = undefined;
      recordLoading.value = false;
      loadingMore.value = false;
    }
  }
}
async function switchView(v:string){view.value=v;app.value='';cap.value='';tab.value='overview';clearRecords();await init()}
async function changeTab(t:string){if(tab.value===t)return;tab.value=t;if(['records','cost'].includes(t))await loadRecords();else clearRecords()}
async function drill(bucket:any){selectedBucket.value=bucket;tab.value='records';await loadRecords()}
async function rank(row:any){if(view.value==='provided')cap.value=row.resourceId||'';else app.value=row.resourceId||'';tab.value='records';await load()}
const returnFilters=()=>({view:applied.value.view,applicationId:applied.value.applicationId,capabilityId:applied.value.capabilityId,range:appliedRange.value,source:applied.value.source,tab:tab.value});
const title=(s:string)=>s==='provided'?'我提供的':s==='all'?'全平台':'我使用的';
const trends = [
  { key: 'calls', title: '调用量', unit: '次' },
  { key: 'successRate', title: '成功率', unit: '%' },
  { key: 'totalTokens', title: '已确认 Token', unit: 'Token' },
  { key: 'confirmedCost', title: '正式费用', unit: '' },
  { key: 'httpAverageDurationMs', title: 'HTTP 平均耗时', unit: 'ms' },
  { key: 'modelAverageFirstOutputMs', title: '模型首段耗时', unit: 'ms' },
  { key: 'modelPostFirstTokenRate', title: '模型后续输出速度', unit: 'Token/s' },
] as const;
const activeTrend = ref<(typeof trends)[number]['key']>('calls');
const trend = computed(() => trends.find(metric => metric.key === activeTrend.value)!);
const performanceTrend = computed(() => ['httpAverageDurationMs', 'modelAverageFirstOutputMs', 'modelPostFirstTokenRate'].includes(activeTrend.value));
const trendHasSamples = computed(() => !performanceTrend.value
  || !!r.data.value?.buckets.some((bucket: Record<string, unknown>) => bucket[activeTrend.value] != null));
const callRows = computed(() => records.value?.items.map(call => ({
  call, timing: recordedTiming(call.performance, call.usage), measured: recordedMeasurement(call.usage),
  model: hasModelStream(call.capabilityType, call.usage),
  session: tab.value === 'records' && modelTrialSession(call),
})) ?? []);
const numberFormat = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 8 });
const formatNumber = (value: number | string) => numberFormat.format(Number(value));
</script>

<template>
  <div class="head observation-head">
    <h1>调用与用量</h1>
    <div class="scope-switch" role="group" aria-label="统计视角">
      <button v-for="v in ['used','provided',...(isAdmin?['all']:[])]" :key="v"
        :class="{primary:view===v}" :aria-pressed="view===v" @click="switchView(v)">{{ title(v) }}</button>
    </div>
  </div>

  <form class="toolbar observation-controls" @submit.prevent="load">
    <label>时间范围
      <select v-model="range">
        <option value="1">近 24 小时 · 按小时</option>
        <option value="7">近 7 天 · 按天</option>
        <option value="14">近 14 天 · 按天</option>
        <option value="30">近 30 天 · 按天</option>
      </select>
    </label>
    <select v-model="app" aria-label="应用筛选">
      <option value="">全部{{view==='provided'?'使用方':'应用'}}</option>
      <option v-for="a in apps" :key="a.applicationId" :value="a.applicationId">{{ a.name }}</option>
    </select>
    <CapabilityFilter v-model="cap"/>
    <select v-model="source" aria-label="调用来源">
      <option value="">全部来源</option><option value="FORMAL">应用正式调用</option><option value="TRIAL">网页试用</option>
    </select>
    <button type="submit">筛选</button>
  </form>

  <p class="small muted observation-window">
    <span>{{formatTime(applied.startedFrom)}} 至 {{formatTime(applied.startedBefore)}}（北京时间）</span>
    <span>仅统计已入库调用</span>
  </p>

  <RemoteState :loading="initializing||r.loading.value" :error="r.error.value" @retry="load">
    <template v-if="summary">
      <div class="panel metric-strip">
        <section class="metric-card">
          <h2>调用次数</h2><p class="metric">{{ formatNumber(summary.calls) }}</p>
          <span class="muted">成功率 {{summary.successRate===null?'—':summary.successRate.toFixed(1)+'%'}}</span>
        </section>
        <section class="metric-card">
          <h2>已确认 Token</h2><p class="metric">{{ summary.totalTokens==null?'—':formatNumber(summary.totalTokens) }}</p>
          <span class="muted">{{ formatNumber(summary.unknownUsageCalls) }} 次模型调用待确认用量</span>
        </section>
        <section class="metric-card">
          <h2>已核算正式费用</h2><p class="metric">{{ summary.pricedCalls ? currency+' '+formatNumber(summary.confirmedCost) : '—' }}</p>
          <span class="muted">{{ formatNumber(summary.pendingCostCalls) }} 次待核算</span>
          <span v-if="summary.otherCurrencyCalls" class="muted"> · {{summary.otherCurrencyCalls}} 次为其他币种</span>
        </section>
      </div>

      <div class="tabs observation-tabs" aria-label="统计内容">
        <button v-for="[key,name] in [['overview','趋势总览'],['records','调用记录'],['usage','用量分布'],['cost','费用明细']]"
          :key="key" :class="{active:tab===key}" :aria-pressed="tab===key" @click="changeTab(key!)">{{ name }}</button>
      </div>

      <div v-if="selectedBucket" class="active-window">
        <span>{{ selectedBucket.bucket.replace('T',' ') }} 的调用</span>
        <button type="button" @click="selectedBucket=undefined;changeTab('overview')">返回完整趋势</button>
      </div>

      <div v-if="tab==='overview'||tab==='usage'" class="observation-body" :class="{ 'usage-only': tab==='usage' }">
        <section v-if="tab==='overview'" class="chart-stage panel">
          <div class="chart-controls" role="group" aria-label="趋势指标">
            <button v-for="metric in trends" :key="metric.key" type="button" :aria-pressed="activeTrend===metric.key" @click="activeTrend=metric.key">{{ metric.title }}</button>
          </div>
          <TrendChart v-if="trendHasSamples" :key="activeTrend" :buckets="r.data.value!.buckets" :metric="activeTrend"
            :title="trend.title" color="var(--primary)" :unit="activeTrend==='confirmedCost'?currency:trend.unit" @point="drill">
            <p class="small muted trend-instructions">
              <template v-if="activeTrend==='modelPostFirstTokenRate'">按成功流式调用在首段之后的输出 Token 和首末输出间隔估算。</template>
              <template v-else-if="activeTrend==='modelAverageFirstOutputMs'">成功流式调用从网关收到请求到首段模型输出的平均时间。</template>
              <template v-else-if="activeTrend==='httpAverageDurationMs'">成功 HTTP 接口的网关耗时均值，含按 HTTP 接入的 OCR 和工作流。</template>
              选择时间点查看对应的调用记录。
            </p>
          </TrendChart>
          <p v-else class="performance-empty muted" role="status">所选范围暂无可用的性能采集数据。</p>
        </section>
        <section class="panel usage-ranking">
          <h2>{{view==='provided'?'能力使用分布':'应用调用分布'}}</h2>
          <ul v-if="r.data.value!.ranking.length">
            <li v-for="item in r.data.value!.ranking" :key="item.resourceId||'trial'">
              <button type="button" @click="rank(item)">{{ item.name||'网页试用 / 未关联应用' }}</button>
              <span>{{ formatNumber(item.calls) }} 次</span>
              <div class="rank-indicator" aria-hidden="true"><i :style="{width:(item.calls/Math.max(1,r.data.value!.ranking[0]?.calls || 1)*100)+'%'}"></i></div>
            </li>
          </ul>
          <p v-else class="muted">当前范围暂无记录</p>
          <p v-if="Number(summary.trialEstimate) > 0" class="trial-total">试用估算 {{ currency }} {{ formatNumber(summary.trialEstimate) }}</p>
        </section>
      </div>

      <RemoteState v-if="tab==='records'||tab==='cost'" :loading="recordLoading" :error="recordsError"
        :empty="records?.items.length===0" @retry="loadRecords()">
        <section class="panel table-wrap">
          <table>
            <thead><tr><th>调用 / 时间</th><th>应用 / 能力</th><th>结果</th><th>记录状态</th><th>实际用量</th><th v-if="tab==='records'">性能</th><th v-if="tab==='cost'">最新核算</th></tr></thead>
            <tbody>
              <tr v-for="{call:c,timing,model,measured,session} in callRows" :key="c.callId">
                <td>
                  <template v-if="session">
                    <RouterLink class="call-link" :to="{path:'/calls/'+c.callId+'/session',query:returnFilters()}">查看会话</RouterLink>
                    <small>最近 {{ formatTime(c.startedAt) }}<template v-if="c.sessionCallCount>1"> · {{ !supportsGroupedRecords && records?.hasMore ? '已加载' : '本时段' }} {{ c.sessionCallCount }} 轮</template></small>
                  </template>
                  <template v-else>
                    <RouterLink class="call-link" :to="{path:'/calls/'+c.callId,query:{...returnFilters(),session:c.sessionKey?c.callId:undefined}}">{{c.callId}}</RouterLink>
                    <div class="call-row-links"><small>{{formatTime(c.startedAt)}}</small>
                      <RouterLink v-if="c.sessionKey" :to="{path:'/calls/'+c.callId+'/session',query:returnFilters()}">查看会话</RouterLink>
                    </div>
                  </template>
                </td>
                <td>{{c.applicationName||(c.source==='TRIAL'?'网页试用':'未关联应用')}}<small>{{c.capabilityName||c.capabilityId||'未关联能力'}}</small></td>
                <td><Status :value="c.status"/></td><td><Status :value="c.captureState"/></td>
                <td>
                  {{session?'—':timing.usage?formatNumber(timing.usage.totalTokens)+' Token':measured?formatNumber(measured.value)+' '+measured.unit:c.usage?.state==='MODEL_NOT_CALLED'?'响应缓存命中':model?'用量未确认':'—'}}
                  <small v-if="tab==='cost'"><RouterLink :to="{path:'/calls/'+c.callId,query:{...returnFilters(),tab:'cost',session:c.sessionKey?c.callId:undefined}}">查看核算结果</RouterLink></small>
                </td>
                <td v-if="tab==='records'">
                  <span v-if="session" class="muted">—</span>
                  <PerformanceFacts v-else-if="timing.durationMs!==undefined || timing.responseBytes!==undefined"
                    :timing="timing" :model="model" :complete="c.status==='SUCCEEDED'" />
                  <span v-else class="muted">未采集</span>
                </td>
                <td v-if="tab==='cost'">
                  <template v-if="c.source==='TRIAL'">
                    <span v-if="c.estimateAmount!=null">试用估算 {{c.currency}} {{formatNumber(c.estimateAmount)}}</span>
                    <Status v-else-if="c.estimateState" :value="c.estimateState"/><span v-else>{{ missingCallCostLabel(c) }}</span>
                    <small>与应用账单分开</small>
                  </template>
                  <template v-else>
                    <span v-if="c.costAmount!=null">{{c.currency}} {{formatNumber(c.costAmount)}}</span><span v-else-if="!c.costState">{{ missingCallCostLabel(c) }}</span>
                    <small v-if="c.costState"><Status :value="c.costState"/></small>
                  </template>
                </td>
              </tr>
            </tbody>
          </table>
          <p v-if="moreError" class="error" role="alert">{{moreError}}</p>
          <button v-if="records?.hasMore" :disabled="loadingMore" @click="loadRecords(true)">
            {{loadingMore ? '正在加载更多…' : moreError ? '重试加载更多' : '加载更多'}}
          </button>
        </section>
      </RemoteState>

      <details v-if="tab==='overview'" class="panel observation-details">
        <summary>趋势数据表与计算口径</summary>
        <p class="small muted">成功率以已记录调用为分母，Token 只累计确认用量。正式金额与试用估算分开。</p>
        <div class="table-wrap">
          <table>
            <thead><tr><th>时段</th><th>调用</th><th>成功率</th><th>确认 Token</th><th>已核算正式金额</th><th>待核算</th></tr></thead>
            <tbody>
              <tr v-for="bucket in r.data.value!.buckets" :key="bucket.bucket">
                <td><button @click="drill(bucket)">{{bucket.bucket}}</button></td><td>{{formatNumber(bucket.calls)}}</td>
                <td>{{bucket.successRate===null?'—':bucket.successRate.toFixed(1)+'%'}}</td>
                <td>{{bucket.totalTokens==null?'—':formatNumber(bucket.totalTokens)}}</td>
                <td>{{bucket.pricedCalls?formatNumber(bucket.confirmedCost):'—'}}</td><td>{{formatNumber(bucket.pendingCostCalls)}}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </details>
    </template>
  </RemoteState>
</template>

<style scoped>
.observation-head { align-items:center; flex-wrap:wrap; margin-bottom:20px; }
.observation-head h1 { margin:0; }
.observation-controls { align-items:flex-start; margin-bottom:8px; }
.observation-controls > label { display:flex; align-items:center; gap:8px; color:var(--secondary); }
.observation-controls :deep(.capability-filter details) { margin:4px 0 0; }
.observation-window { display:flex; flex-wrap:wrap; gap:4px 12px; margin:0 0 16px; }
.metric-strip { display:grid; grid-template-columns: repeat(3,minmax(0,1fr)); padding:0; margin-bottom:16px; }
.metric-card { padding:16px 20px; }
.metric-card + .metric-card { border-left:1px solid var(--line); }
.metric-card h2 { margin:0 0 8px; color:var(--muted); font-size:13px; font-weight:500; }
.metric-card .metric { margin:0 0 4px; }
.observation-tabs { margin-bottom:16px; }
.observation-body { display:grid; grid-template-columns:minmax(0,2.6fr) minmax(224px,1fr); align-items:start; gap:16px; }
.observation-body.usage-only { grid-template-columns:minmax(0,1fr); }
.chart-stage { padding:0; overflow:hidden; }
.chart-controls { display:flex; flex-wrap:wrap; gap:4px; padding:12px 16px; border-bottom:1px solid var(--line); }
.chart-controls button { min-height:32px; padding:4px 8px; background:transparent; border-color:transparent; }
.chart-controls button[aria-pressed=true] { color:var(--primary); background:var(--primary-wash); }
.chart-stage :deep(.trend-chart) { border:0; padding:16px 24px 12px; }
.chart-stage :deep(svg) { max-height:276px; }
.trend-instructions { margin:4px 0 0; }
.performance-empty { padding: 12px 16px; }
.usage-ranking h2 { margin-bottom:8px; }
.usage-ranking ul { list-style:none; margin:0; padding:0; }
.usage-ranking li { display:grid; grid-template-columns:minmax(0,1fr) auto; align-items:baseline; gap:4px 8px; padding:12px 0; border-bottom:1px solid var(--line); }
.usage-ranking li:last-of-type { border-bottom:0; }
.usage-ranking li > button { border:0; min-height:0; padding:0; text-align:left; overflow-wrap:anywhere; }
.usage-ranking li > span { color:var(--muted); font-size:12px; font-variant-numeric:tabular-nums; }
.rank-indicator { grid-column:1/-1; height:3px; background:var(--surface-inset); }
.rank-indicator i { display:block; height:100%; background:var(--primary); }
.trial-total { margin:12px 0 0; color:var(--muted); font-size:12px; }
.active-window { display:flex; justify-content:space-between; align-items:center; margin-bottom:12px; padding:8px 12px; background:var(--primary-wash); border-radius:8px; }
.call-link { font:12px var(--font-mono); overflow-wrap:anywhere; }
.call-row-links { display:flex; flex-wrap:wrap; align-items:baseline; gap:4px 10px; }
.call-row-links a { font-size:12px; }
.table-wrap :deep(.performance-facts) { margin:0; gap:6px 12px; }
.observation-details > summary { font-size:13px; }
@media (max-width:1100px) {
  .observation-body { grid-template-columns:minmax(0,1fr); }
}
@media (max-width:690px) {
  .metric-strip { grid-template-columns:1fr; }
  .metric-card + .metric-card { border-left:0; border-top:1px solid var(--line); }
}
</style>
