<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { api, command, errorMessage, query, type Page } from '../api';
import { capabilityTypes, invocationScopeLabel } from '../capability-labels';
import { capabilityPurposeSummary } from '../capability-purposes';
import CallGuideDetails from '../components/CallGuideDetails.vue';
import Modal from '../components/Modal.vue';
import RemoteState from '../components/RemoteState.vue';
import Status from '../components/Status.vue';
import { mergePageItems } from '../paged-options';
import { notify, subscribeMarketUpdates } from '../state';
import { useRemote } from '../useRemote';
import { refreshOnReturn } from '../refresh-on-return';
import { useTrialRefresh } from '../useTrialRefresh';

const route = useRoute();
const id = computed(() => String(route.params.id));
const market = computed(() => ({ path: '/market', query: { q: route.query.q, purpose: route.query.purpose, type: route.query.type } }));
const remote = useRemote(async signal => {
  const path = '/market/capabilities/' + id.value;
  const [cap, interfaces, gateway] = await Promise.all([
    api(path, { signal }), api<any[]>(path + '/interfaces', { signal }), api('/platform/gateway', { signal }),
  ]);
  return { cap, interfaces, gateway };
}, { retainData: true });
const { data } = remote;
const selectedApp = ref('');
const selectedInterfaces = ref<string[]>([]);
const showApply = ref(false);
const apps = ref<any[]>([]);
const appSearch = ref('');
const appsQuery = ref('');
const appPage = ref<Page>();
const appsBusy = ref(false);
const appsError = ref<{ message: string; term: string; more: boolean; initialize: boolean }>();
const newApp = ref('');
const creating = ref(false);
const submitting = ref(false);
const formError = ref('');
const from = ref('');
const until = ref('');
const copied = ref('');
const requestedFor = ref<{ id: string; name: string; needsKey: boolean }>();
let appRequest: AbortController | undefined;
let copyTimer: ReturnType<typeof setTimeout> | undefined;
let stopMarketUpdates = () => {};
let stopRefresh = () => {};
useTrialRefresh(
  () => !!data.value?.cap.trialPreparing || !!data.value?.interfaces.some(item => item.trialPreparing),
  async () => { if (!remote.loading.value) await remote.load(); },
);

watch(id, () => {
  data.value = undefined;
  requestedFor.value = undefined;
  closeApply();
  void remote.load();
}, { immediate: true });
onMounted(() => {
  stopMarketUpdates = subscribeMarketUpdates(changed => { if (!changed || changed===id.value) void remote.load(); });
  stopRefresh = refreshOnReturn(document, window, remote.load, () => !remote.loading.value);
});
onUnmounted(() => {
  stopMarketUpdates();
  stopRefresh();
  clearTimeout(copyTimer);
  appRequest?.abort();
});

async function loadApps(more = false, initialize = false, term = more ? appsQuery.value : appSearch.value.trim()) {
  const cursor = more ? appPage.value?.nextCursor : undefined;
  if (more && !cursor) return;
  appRequest?.abort();
  const request = new AbortController();
  appRequest = request;
  appsError.value = undefined;
  appsBusy.value = true;
  try {
    const page = await api<Page>('/applications/page?' + query({
      view: 'managed', q: term, limit: 30, cursor,
    }), { signal: request.signal });
    if (request.signal.aborted) return;
    const selected = apps.value.filter(app => app.applicationId === selectedApp.value);
    apps.value = mergePageItems(more ? apps.value : page.items, more ? page.items : selected, app => app.applicationId);
    appPage.value = page;
    appsQuery.value = term;
    if (initialize && apps.value.length === 1) selectedApp.value = apps.value[0].applicationId;
  } catch (error) {
    if (!request.signal.aborted) appsError.value = { message: errorMessage(error), term, more, initialize };
  } finally {
    if (appRequest === request) appsBusy.value = false;
  }
}

function retryApps() {
  const failed = appsError.value;
  if (failed) return loadApps(failed.more, failed.initialize, failed.term);
}

function apply() {
  from.value = '';
  until.value = '';
  appSearch.value = '';
  appsQuery.value = '';
  formError.value = '';
  newApp.value = '';
  apps.value = [];
  appPage.value = undefined;
  selectedApp.value = '';
  const offered = data.value?.interfaces ?? [];
  selectedInterfaces.value = offered.length === 1 ? [offered[0].interfaceId] : [];
  showApply.value = true;
  void loadApps(false, true);
}

function closeApply() {
  appRequest?.abort();
  showApply.value = false;
}

async function createApp() {
  const name = newApp.value.trim();
  if (!name || creating.value) return;
  creating.value = true;
  formError.value = '';
  try {
    const app = await command('/applications', { name });
    if (!showApply.value) return;
    apps.value = mergePageItems(apps.value, [app], item => item.applicationId);
    selectedApp.value = app.applicationId;
    newApp.value = '';
  } catch (error) {
    formError.value = errorMessage(error);
  } finally {
    creating.value = false;
  }
}

async function submit() {
  if (submitting.value) return;
  if (!selectedApp.value || !selectedInterfaces.value.length) {
    formError.value = '请选择应用和至少一个接口。';
    return;
  }
  if (from.value && until.value && from.value >= until.value) {
    formError.value = '截止时间需要晚于开始时间。';
    return;
  }
  submitting.value = true;
  formError.value = '';
  const capabilityId = id.value;
  const appId = selectedApp.value;
  try {
    const timed = data.value?.cap.grantValiditySupported !== false;
    await command('/capabilities/' + capabilityId + '/usage-requests', {
      applicationId: appId, interfaceIds: selectedInterfaces.value,
      validFrom: timed && from.value ? new Date(from.value).toISOString() : null,
      expiresAt: timed && until.value ? new Date(until.value).toISOString() : null,
    });
    if (capabilityId !== id.value) return;
    const app = apps.value.find(app => app.applicationId === appId);
    requestedFor.value = { id: appId, name: app?.name || '所选应用', needsKey: app?.hasActiveCredential === false };
    closeApply();
  } catch (error) {
    formError.value = errorMessage(error);
  } finally {
    submitting.value = false;
  }
}

type Endpoint = { path: string; interfaceId: string; protocol?: string; operation?: { jsonValue?: string } };
function endpoint(item: Endpoint) {
  const url = (data.value?.gateway.publicGatewayUrl || '') + item.path;
  if (item.protocol !== 'OPENAI_REALTIME') return url;
  const model = item.operation?.jsonValue;
  return url.replace(/^http/, 'ws') + (model ? '?model=' + encodeURIComponent(model) : '');
}
const interfacesSection = ref<HTMLElement>();
function showTrialInterfaces() {
  interfacesSection.value?.scrollIntoView({block:'start'});
  interfacesSection.value?.focus({preventScroll:true});
}
const directTrial = computed(() => {
  const ready = data.value?.interfaces.filter(item => item.canTrial) || [];
  return data.value?.interfaces.length === 1 ? ready[0] : undefined;
});

async function copyAddress(item: Endpoint) {
  try {
    await navigator.clipboard.writeText(endpoint(item));
    copied.value = item.interfaceId;
    clearTimeout(copyTimer);
    copyTimer = setTimeout(() => { copied.value = ''; }, 2200);
    notify('已复制调用地址');
  } catch {
    notify('无法访问剪贴板，可以选中地址后手动复制。');
  }
}
</script>

<template>
  <RouterLink class="detail-back" :to="market">返回 AI 能力市场</RouterLink>
  <RemoteState :loading="remote.loading.value && !data" :error="remote.error.value" @retry="remote.load">
    <template v-if="data">
      <div class="head detail-head">
        <div>
          <h1>{{ data.cap.name }}</h1>
          <div class="detail-meta">
            <span>{{ capabilityPurposeSummary(data.cap) || capabilityTypes[data.cap.type] || data.cap.type }}</span>
            <span>{{ data.cap.ownerName || '能力提供者' }}</span>
            <Status v-if="data.cap.status !== 'PUBLISHED'" :value="data.cap.status" />
          </div>
        </div>
        <div class="detail-actions">
          <RouterLink v-if="data.cap.canManage" class="button" :to="'/manage/' + id">管理能力</RouterLink>
          <RouterLink v-if="directTrial" class="button primary" :to="`/trial/${id}/${directTrial.interfaceId}`">立即试用</RouterLink>
          <button v-else-if="data.interfaces.some(item => item.canTrial)" class="primary" type="button" @click="showTrialInterfaces">选择试用接口</button>
        </div>
      </div>
      <div class="detail-layout">
        <section ref="interfacesSection" tabindex="-1" class="panel detail-interfaces" aria-labelledby="interfaces-title">
          <div class="detail-section-head"><h2 id="interfaces-title">已发布接口</h2><span>{{ data.interfaces.length }} 个</span></div>
          <p v-if="!data.interfaces.length" class="muted">当前没有可调用的接口。</p>
          <p v-else-if="data.interfaces.length>1" class="small muted">请选择具体接口查看调用参数、试用或申请授权。</p>
          <article v-for="item in data.interfaces" :key="item.interfaceId" class="endpoint">
            <div class="endpoint-top">
              <div><h3>{{ item.key }}</h3><span v-if="item.connectionMethod || item.operation?.method || item.methods?.length" class="endpoint-methods">{{ item.connectionMethod || item.operation?.method || item.methods.join(' / ') }}</span></div>
              <div class="endpoint-actions">
                <RouterLink v-if="data.cap.canManage && data.interfaces.length>1" class="button" :aria-label="'管理接口 '+item.key"
                  :to="{path:'/manage/'+id,query:{interface:item.interfaceId}}">管理此接口</RouterLink>
                <RouterLink v-if="item.canTrial && !directTrial" class="button primary" :to="`/trial/${id}/${item.interfaceId}`"
                  :aria-label="'试用接口 '+item.key">试用此接口</RouterLink>
                <span v-else-if="!item.canTrial && item.trialPreparing" class="muted small" role="status">正在准备试用</span>
                <span v-else-if="!item.canTrial" class="muted small">暂未开放网页试用</span>
              </div>
            </div>
            <p v-if="item.protocolLabel" class="small muted">{{ item.protocolLabel }}</p>
            <p v-if="item.connectionHint" class="muted small">{{ item.connectionHint }}</p>
            <div v-if="item.path" class="endpoint-address">
              <code>{{ endpoint(item) }}</code>
              <button type="button" @click="copyAddress(item)" aria-label="复制调用地址">{{ copied === item.interfaceId ? '已复制' : '复制地址' }}</button>
            </div>
            <dl v-if="item.domains?.length || item.logicalModel || item.operation?.jsonField || item.modelPredicates?.length" class="endpoint-details">
              <template v-if="item.domains?.length"><dt>访问域名</dt><dd>{{ item.domains.join('、') }}</dd></template>
              <template v-if="item.logicalModel"><dt>调用模型</dt><dd>{{ item.logicalModel }}</dd></template>
              <template v-if="item.operation?.jsonField && !item.logicalModel"><dt>请求条件</dt><dd>{{ item.operation.jsonField }} = {{ item.operation.jsonValue }}</dd></template>
              <template v-if="item.modelPredicates?.length"><dt>模型匹配</dt><dd>{{ item.modelPredicates.map((model: any) => model.matchValue).join('、') }}</dd></template>
            </dl>
            <CallGuideDetails v-if="item.callGuide" :guide="item.callGuide"
              :url="(data.gateway.publicGatewayUrl || '') + item.path" :protocol="item.protocol"
              :access-mode="item.accessMode || data.cap.accessMode" />
          </article>
        </section>
        <section class="panel access-panel" aria-labelledby="access-title">
          <h2 id="access-title">接入与授权</h2>
          <p>{{ data.cap.accessSummary || '在这里查看能力的接入要求。' }}</p>
          <div v-if="requestedFor" class="grant-receipt">
            <p role="status">{{ requestedFor.name }}的申请已提交，等待审批。</p>
            <RouterLink :to="'/applications/'+requestedFor.id">查看申请进度</RouterLink>
            <p v-if="requestedFor.needsKey" class="small muted">
              应用还没有生效的 Key。
              <RouterLink :to="{path:'/applications/'+requestedFor.id,query:{tab:'keys'}}">配置应用 Key</RouterLink>
            </p>
          </div>
          <button v-if="data.cap.canApply" type="button" :class="{ primary: !directTrial }" @click="apply">申请接口授权</button>
          <p v-else-if="data.cap.accessMode !== 'ACCESS_REVIEW' && data.cap.accessMode !== 'PUBLIC'" class="small muted">需要调整权限时，请联系平台管理员。</p>
          <RouterLink v-if="data.cap.canApply" to="/applications" class="access-apps">管理我的应用</RouterLink>
        </section>
      </div>
    </template>
  </RemoteState>
  <Modal v-if="showApply" title="申请接口使用授权" :dismissible="!submitting && !creating" @close="closeApply">
    <div class="grant-content">
      <h3>使用方应用</h3>
      <p class="small muted">请选择你负责的应用。仅作为协作者的应用需请负责人提交申请。</p>
      <form v-if="apps.length || appSearch || appsQuery" class="toolbar grant-search" @submit.prevent="loadApps()">
        <input v-model="appSearch" placeholder="按应用名称搜索" aria-label="搜索应用名称" maxlength="100">
        <button type="submit" :disabled="appsBusy">搜索</button>
      </form>
      <p v-if="appsBusy && !apps.length" class="small muted" role="status">正在读取应用…</p>
      <label v-if="apps.length" class="field">选择应用
        <select v-model="selectedApp" :disabled="appsBusy && !apps.length">
          <option value="" disabled>{{ appsBusy ? '正在读取应用…' : '请选择一个应用' }}</option>
          <option v-for="app in apps" :key="app.applicationId" :value="app.applicationId">{{ app.name }}</option>
        </select>
        <small>通过审批后，可使用该应用的 Key 调用接口。</small>
      </label>
      <div v-if="appsError" class="grant-list-error">
        <p class="error" role="alert">{{ appsError.more ? '没有加载到更多应用' : '应用列表加载失败' }}：{{ appsError.message }}</p>
        <button type="button" :disabled="appsBusy" @click="retryApps">{{ appsError.more ? '重试加载更多应用' : '重新加载应用' }}</button>
      </div>
      <p v-else-if="!appsBusy && !apps.length && appsQuery" class="muted small">没有匹配的应用。</p>
      <button v-if="appPage?.hasMore && !appsError" type="button" :disabled="appsBusy" @click="loadApps(true)">加载更多应用</button>
      <details v-if="(!appsBusy && !appsError) || apps.length" :open="!apps.length && !appsQuery || undefined">
        <summary>创建应用</summary>
        <label class="field">应用名称<input v-model="newApp" maxlength="100"></label>
        <button type="button" :disabled="!newApp.trim() || creating" @click="createApp">{{ creating ? '正在创建…' : '创建并选择' }}</button>
      </details>
      <fieldset class="grant-interfaces">
        <legend>授权接口</legend>
        <label v-for="item in data?.interfaces" :key="item.interfaceId" class="grant-option">
          <input v-model="selectedInterfaces" type="checkbox" :value="item.interfaceId">
          <span><strong>{{ item.key }}</strong><code>{{ invocationScopeLabel(item) }}</code></span>
        </label>
      </fieldset>
      <details v-if="data?.cap.grantValiditySupported !== false">
        <summary>设置授权期限（可选）</summary>
        <div class="grid two">
          <label class="field">开始时间（可留空）<input v-model="from" type="datetime-local"></label>
          <label class="field">截止时间（可留空）<input v-model="until" type="datetime-local"></label>
        </div>
      </details>
      <p v-if="formError" class="error" role="alert">{{ formError }}</p>
    </div>
    <template #footer>
      <div class="actions grant-actions">
        <button type="button" :disabled="submitting || creating" @click="closeApply">取消</button>
        <button type="button" class="primary" :disabled="submitting || creating || !selectedApp || !selectedInterfaces.length" @click="submit">{{ submitting ? '正在提交…' : '提交申请' }}</button>
      </div>
    </template>
  </Modal>
</template>

<style scoped>
.detail-back { display: inline-block; margin-bottom: 16px; font-size: 13px; }
.grant-receipt { margin: 16px 0; padding: 12px 0; border-block: 1px solid var(--line); overflow-wrap: anywhere; }
.grant-receipt p { margin: 0 0 6px; }
.grant-receipt p:last-child { margin: 8px 0 0; }
.detail-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; color: var(--muted); }
.detail-meta > span + span { border-left: 1px solid var(--line); padding-left: 12px; }
.detail-head { align-items: flex-end; flex-wrap: wrap; }
.detail-actions { display: flex; gap: 8px; flex-wrap: wrap; }
.detail-layout { display: grid; grid-template-columns: minmax(0, 1fr) minmax(230px, 272px); gap: 20px; align-items: start; }
.detail-interfaces { scroll-margin-top: calc(var(--bar-height) + 12px); }
.endpoint-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.detail-section-head { display: flex; justify-content: space-between; align-items: baseline; gap: 10px; padding-bottom: 10px; }
.detail-section-head > span { color: var(--muted); font-size: 13px; }
.detail-section-head h2 { margin: 0; }
.detail-interfaces { overflow: hidden; }
.endpoint { border-top: 1px solid var(--line); padding: 14px 0 16px; }
.endpoint:last-child { padding-bottom: 0; }
.endpoint-top { display: flex; justify-content: space-between; align-items: center; gap: 10px; margin-bottom: 9px; }
.endpoint-top h3 { display: inline; margin: 0 9px 0 0; }
.endpoint-methods { color: var(--primary); font-family: var(--font-mono); font-size: 12px; font-weight: 500; }
.endpoint-address { display: flex; gap: 12px; align-items: center; justify-content: space-between; background: var(--surface-inset); padding: 8px 8px 8px 12px; border-radius: var(--control-radius); }
.endpoint-address code { font-size: 12px; }
.endpoint-address button { min-height: 30px; padding: 4px 8px; flex-shrink: 0; font-size: 12px; }
.endpoint-details { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 4px 14px; margin: 12px 0 3px; font-size: 13px; }
.endpoint-details dt { color: var(--muted); }
.endpoint-details dd { margin: 0; overflow-wrap: anywhere; }
.access-panel { background: var(--surface-inset); }
.access-panel h2 { margin-bottom: 8px; }
.access-panel p { font-size: 13px; color: var(--muted); }
.access-apps { display: block; width: fit-content; margin-top: 14px; font-size: 13px; }
.grant-search input { flex: 1; min-width: 0; }
.grant-content details .field, .grant-content details .grid { margin-top: 14px; }
.grant-interfaces legend { padding: 0; margin-bottom: 6px; font-weight: 630; }
.grant-option { display: flex; gap: 9px; cursor: pointer; padding: 8px 0; align-items: flex-start; }
.grant-option code { display: block; font-size: 12px; color: var(--muted); overflow-wrap: anywhere; }
.grant-actions { border-top: 1px solid var(--line); padding-top: 14px; }
@media (max-width: 1000px) { .detail-layout { grid-template-columns: 1fr; } }
@media (max-width: 440px) { .endpoint-address { flex-wrap: wrap; } .endpoint-address button { margin-left: auto; } }
</style>
