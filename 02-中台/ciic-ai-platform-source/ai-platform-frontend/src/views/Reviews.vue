<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { api, ApiError, command, errorMessage, query, type Page } from '../api';
import { isAdmin, notify } from '../state';
import { grantInterfaceLabels } from '../capability-labels';
import { followOperation, operationTerminal, type Operation } from '../operation-tracking';
import { refreshOnReturn } from '../refresh-on-return';
import { useRemote } from '../useRemote';
import Modal from '../components/Modal.vue';
import RemoteState from '../components/RemoteState.vue';
import Status from '../components/Status.vue';

const route = useRoute();
const router = useRouter();
const kind = computed(() => route.query.kind==='publication'?'publication':'usage');
const selected = ref<any>();
const reason = ref('');
const busy = ref(false);
const loadingMore = ref(false);
const moreError = ref(false);
let nextPage: AbortController | undefined;
const error = ref('');
const outcome = ref<{ applicationName: string; capabilityName: string; operation: Operation }>();
const outcomeError = ref('');
let operationController: AbortController | undefined;
let alive = true;
const r = useRemote(signal => api<Page>('/reviews/page?'+query({kind:kind.value,limit:50}),{signal}));
const items = computed(() => (r.data.value?.items ?? []).map(item => ({ ...item,
  gatewayLinked: item.capabilitySource === 'GATEWAY',
  interfaces: kind.value === 'usage' ? grantInterfaceLabels(item) : undefined,
})));
const canRefresh = computed(() => !selected.value && !busy.value && !loadingMore.value && !r.loading.value);
let stopRefresh: (() => void) | undefined;
function cancelPagination() {
  nextPage?.abort();
  nextPage = undefined;
  loadingMore.value = false;
  moreError.value = false;
}
function load() {
  if (!selected.value) error.value = '';
  cancelPagination();
  return r.load();
}
onMounted(() => {
  stopRefresh = refreshOnReturn(document, window, load, () => canRefresh.value);
});
onUnmounted(() => {
  alive = false;
  stopRefresh?.();
  operationController?.abort();
  cancelPagination();
});
watch(kind, () => {
  error.value='';
  void load();
},{immediate:true});
function selectKind(value:'usage'|'publication'){
  void router.replace({path:'/reviews',query:{kind:value}});
}
function revisionLink(item:any){
  return {path:'/manage/'+item.capabilityId,query:{revision:item.revisionId}};
}

async function usageDecision(item:any,approved:boolean){
  if(busy.value||(!approved&&!reason.value.trim()))return;
  busy.value=true;
  error.value='';
  try{
    const result = await command('/grants/'+item.grantId+(approved?'/approve':'/reject'),
      approved?{}:{reason:reason.value.trim()},item.capabilityVersion);
    if (!alive) return;
    if (approved && result.operationId) {
      outcome.value = { applicationName: item.applicationName, capabilityName: item.capabilityName, operation: result };
      void watchApproval(result.operationId);
    } else {
      notify(approved?'使用授权已批准。':'已拒绝使用申请。');
    }
    selected.value=undefined;
    await load();
  }catch(e){
    if (alive) error.value = e instanceof ApiError && e.code === 'VERSION_CONFLICT'
      ? '能力在你查看申请后发生了变化。' + (selected.value ? '请关闭弹窗，刷新列表后重新核对。' : '请刷新列表，重新核对申请范围后再处理。')
      : errorMessage(e);
  }finally{busy.value=false}
}
async function watchApproval(id: string) {
  operationController?.abort();
  const request = new AbortController();
  operationController = request;
  outcomeError.value = '';
  try {
    const result = await followOperation(signal => api('/capability-operations/' + id, { signal }), value => {
      if (outcome.value?.operation.operationId === id) outcome.value.operation = value;
    }, request.signal);
    if (!request.signal.aborted && result.state !== 'SUCCEEDED' && kind.value === 'usage') {
      await load();
    }
  } catch (reason) {
    if (!request.signal.aborted) outcomeError.value = errorMessage(reason);
  }
}
async function loadMore() {
  const current = r.data.value;
  const queue = kind.value;
  const cursor = current?.nextCursor;
  if (r.loading.value || loadingMore.value || !current?.hasMore || !cursor) return;
  const request = new AbortController();
  nextPage = request;
  loadingMore.value = true;
  moreError.value = false;
  try {
    const next = await api<Page>('/reviews/page?' + query({ kind: queue, limit: 50, cursor }), { signal: request.signal });
    if (nextPage !== request || r.data.value !== current || kind.value !== queue) return;
    const key = queue === 'publication' ? 'revisionId' : 'grantId';
    const seen = new Set(current.items.map(item => item[key]));
    r.data.value = { ...next, items: [...current.items, ...next.items.filter(item => !seen.has(item[key]))] };
  } catch {
    if (nextPage === request && kind.value === queue) moreError.value = true;
  } finally {
    if (nextPage === request) {
      nextPage = undefined;
      loadingMore.value = false;
    }
  }
}
</script>

<template>
  <div class="head">
    <div>
      <h1>申请与审核</h1>
      <p class="muted">审核接口首次上线，处理应用的使用申请。</p>
    </div>
    <button type="button" :disabled="!canRefresh" @click="load()">刷新</button>
  </div>
  <div class="tabs review-tabs" role="group" aria-label="申请类型">
    <button type="button" :class="{active:kind==='usage'}" :aria-pressed="kind==='usage'" @click="selectKind('usage')">接口使用申请</button>
    <button type="button" :class="{active:kind==='publication'}" :aria-pressed="kind==='publication'" @click="selectKind('publication')">首次发布审核</button>
  </div>
  <p class="review-explainer">{{kind==='publication'
    ?'平台管理员审核首次上线的接口配置，可通过审核并发起发布。'
    :'能力负责人审批应用的接口调用权限。'}}</p>
  <section v-if="kind==='usage' && outcome" class="panel approval-outcome" aria-label="本次审核结果">
    <strong>{{outcome.applicationName}} · {{outcome.capabilityName}}</strong>
    <p role="status">{{outcome.operation.state==='SUCCEEDED'?'授权已生效':operationTerminal(outcome.operation.state)?'授权未生效':'正在应用授权'}}</p>
    <p v-if="outcome.operation.errorCode==='APPLICATION_KEY_CONFLICT'" class="small muted">请应用维护者先配置应用 Key，再处理申请。</p>
    <p v-else-if="outcome.operation.errorCode==='PROBE_HTTP_401'" class="small muted">调用检查收到 HTTP 401。请应用维护者确认应用 Key 可以调用该上游接口。</p>
    <p v-else-if="outcome.operation.errorCode && operationTerminal(outcome.operation.state)" class="small muted">请查看该能力的授权配置（{{outcome.operation.errorCode}}）。</p>
    <p v-if="outcomeError" class="error" role="alert">{{outcomeError}}
      <button type="button" @click="watchApproval(outcome.operation.operationId)">重新查询</button>
    </p>
  </section>
  <RemoteState :loading="r.loading.value" :error="r.error.value" @retry="load">
    <div v-if="!items.length" class="panel empty">
      <h2>{{kind==='publication'?'暂无待审核的发布':'暂无待处理的使用申请'}}</h2>
    </div>
    <ul v-else class="review-queue" :aria-label="kind==='publication'?'待审核的发布':'待处理的使用申请'">
      <li v-for="item in items" :key="item.grantId||item.revisionId" class="review-row">
        <div class="review-item">
          <h2>{{item.capabilityName}}</h2>
          <p v-if="kind==='publication'">修订 {{item.number}}</p>
          <template v-else>
            <p>申请应用 {{item.applicationName}}</p>
            <p v-if="item.gatewayLinked" class="review-interfaces">此能力关联现有网关接口。请打开能力详情，核对当前的接口地址和接入方式。</p>
            <ul v-else-if="item.interfaces?.labels.length" class="review-interfaces" aria-label="申请接口">
              <li v-for="scope in item.interfaces.labels" :key="scope.key"><strong>{{scope.key}}</strong> <code>{{scope.endpoint}}</code></li>
            </ul>
            <p v-if="!item.gatewayLinked && item.interfaces?.unknownCount" class="review-interfaces">当前发布版本找不到 {{item.interfaces.unknownCount}} 个申请接口。请先查看能力，核对申请范围。</p>
            <p v-else-if="!item.gatewayLinked && !item.interfaces?.labels.length" class="review-interfaces">这条申请缺少接口信息。请先查看能力，核对申请范围。</p>
          </template>
        </div>
        <Status :value="item.state||item.reviewState"/>
        <RouterLink v-if="kind==='publication'" :to="revisionLink(item)" class="button review-open">{{isAdmin?'前往审核':'查看版本'}}</RouterLink>
        <div v-else class="usage-actions">
          <RouterLink :to="(item.gatewayLinked ? '/capabilities/' : '/manage/') + item.capabilityId">查看能力</RouterLink>
          <button type="button" :disabled="busy" @click="selected=item;reason='';error=''">拒绝</button>
          <button type="button" class="primary" :disabled="busy" @click="usageDecision(item,true)">批准使用申请</button>
        </div>
      </li>
    </ul>
    <p v-if="error&&!selected" class="error" role="alert">{{error}}</p>
    <div v-if="r.data.value?.hasMore" class="review-pagination">
      <p v-if="moreError" class="error" role="alert">暂时无法加载后续审核记录。已显示的记录不受影响。</p>
      <button type="button" :disabled="loadingMore" @click="loadMore">{{ loadingMore ? '正在加载…' : moreError ? '重试加载更多' : '加载更多' }}</button>
    </div>
  </RemoteState>
  <Modal v-if="selected" title="拒绝使用申请" :dismissible="!busy" @close="selected=undefined">
    <p class="muted">{{selected.applicationName}} · {{selected.capabilityName}}</p>
    <label class="field">拒绝原因<textarea v-model="reason" maxlength="1000" required aria-describedby="usage-rejection-hint"></textarea></label>
    <p id="usage-rejection-hint" class="small muted">申请方会在历史申请中看到这段说明。请写明需补充的内容，不要填写 Key 或其他敏感信息。</p>
    <p v-if="error" class="error" role="alert">{{error}}</p>
    <template #footer>
      <div class="actions">
        <button type="button" :disabled="busy" @click="selected=undefined">取消</button>
        <button type="button" class="danger" :disabled="busy||!reason.trim()" @click="usageDecision(selected,false)">确认拒绝</button>
      </div>
    </template>
  </Modal>
</template>

<style scoped>
.review-tabs{margin-bottom:12px}
.review-explainer{margin:0 0 16px;color:var(--muted);font-size:13px}
.review-queue{margin:0 0 14px;padding:0;list-style:none;background:var(--surface);border:1px solid var(--line);border-radius:8px}
.review-row{display:flex;flex-wrap:wrap;align-items:center;gap:18px;padding:16px 20px}
.review-row+.review-row{border-top:1px solid var(--line)}
.review-item{min-width:0;flex:1 1 290px;overflow-wrap:anywhere}
.review-item h2{margin:0 0 4px;font-size:15px;font-weight:650}
.review-item p{margin:0;color:var(--muted);font-size:13px}
.review-item .review-interfaces{font-size:12px}
.usage-actions{display:flex;flex-wrap:wrap;align-items:center;gap:8px}
.usage-actions>a{font-size:13px;margin-right:6px}
.review-pagination p{margin:0 0 8px}
.review-open{color:var(--primary);font-weight:610}
</style>
