<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { api, ApiError, errorMessage, query, type Page } from '../api';
import { capabilityPurposeSummary, directoryPurpose, legacyTypes, purposeLabels } from '../capability-purposes';
import Icon from '../components/Icon.vue';
import RemoteState from '../components/RemoteState.vue';
import { mergePageItems } from '../paged-options';
import { useRemote } from '../useRemote';
import { refreshOnReturn } from '../refresh-on-return';
import { subscribeMarketUpdates } from '../state';
import { useTrialRefresh } from '../useTrialRefresh';

const categories = [{ value: '', label: '全部能力' }, ...Object.entries(purposeLabels).map(([value, label]) => ({ value, label }))];
const route = useRoute();
const router = useRouter();
const filters = computed(() => ({
  q: typeof route.query.q === 'string' ? route.query.q.trim().slice(0, 100) : '',
  purpose: directoryPurpose(route.query.purpose, route.query.type),
}));
const search = ref(filters.value.q);
const searchInput = ref<HTMLInputElement>();
const moreBusy = ref(false);
const moreError = ref('');
let moreRequest: AbortController | undefined;
const trialRequests = new Set<AbortController>();
const marketPath = '/market/capabilities/page';
const pageSize = 24;
let serverPurposeFilters = true;

async function fetchPage(signal: AbortSignal, cursor?: string | null) {
  const { q, purpose } = filters.value;
  const params = { status: 'PUBLISHED', q, limit: pageSize, cursor };
  const request = (filter = {}) => api<Page>(marketPath + '?' + query({ ...params, ...filter }), { signal });
  if (!purpose) {
    const page = await request();
    if (!signal.aborted && page.items.length) serverPurposeFilters = page.items.some(item => Array.isArray(item.purposes));
    return page;
  }
  if (serverPurposeFilters) {
    try {
      return await request({ purpose });
    } catch (failure) {
      if (signal.aborted || cursor || !(failure instanceof ApiError)
        || failure.status !== 422 || failure.code !== 'INVALID_QUERY') throw failure;
      serverPurposeFilters = false;
    }
  }
  const type = legacyTypes[purpose];
  return type ? request({ type }) : { items: [], hasMore: false, nextCursor: null, limit: pageSize };
}

const { data, loading, error, load } = useRemote(signal => fetchPage(signal));
function refresh() {
  moreRequest?.abort();
  for (const request of trialRequests) request.abort();
  moreRequest = undefined;
  moreBusy.value = false;
  moreError.value = '';
  return load();
}

async function refreshTrialAvailability(id?: string) {
  const items = data.value?.items.filter(item => id ? item.capabilityId === id : item.trialPreparing);
  if (!items?.length) return;
  const request = new AbortController();
  trialRequests.add(request);
  try {
    const results = await Promise.allSettled(items.map(item =>
      api('/market/capabilities/' + encodeURIComponent(item.capabilityId), { signal: request.signal })));
    if (request.signal.aborted || !data.value) return;
    const updates = new Map(results.flatMap(result => result.status === 'fulfilled'
      ? [[result.value.capabilityId, result.value] as const] : []));
    data.value = { ...data.value, items: data.value.items.map(item => {
      const updated = updates.get(item.capabilityId);
      if (!updated || item.version > updated.version) return item;
      return { ...item, canTrial: updated.canTrial, trialPreparing: updated.trialPreparing,
        trialInterfaceId: updated.trialInterfaceId, version: updated.version ?? item.version };
    }) };
  } finally {
    trialRequests.delete(request);
  }
}
useTrialRefresh(() => data.value?.items.some(item => item.trialPreparing) ?? false, refreshTrialAvailability);

watch([() => filters.value.q, () => filters.value.purpose], ([q]) => {
  search.value = q;
  void refresh();
}, { immediate: true });
const canRefresh = () => !loading.value && !moreBusy.value && (!data.value || data.value.items.length <= data.value.limit);
let stopRefresh = () => {};
let stopMarketUpdates = () => {};
onMounted(() => {
  stopRefresh = refreshOnReturn(document, window, refresh, canRefresh);
  stopMarketUpdates = subscribeMarketUpdates(id => {
    if (id) void refreshTrialAvailability(id);
    else if (canRefresh()) void refresh();
  });
});
onUnmounted(() => {
  stopRefresh();
  stopMarketUpdates();
  moreRequest?.abort();
  for (const request of trialRequests) request.abort();
});

function setFilters(q: string, purpose: string) {
  return router.replace({ path: '/market', query: { q: q.trim() || undefined, purpose: purpose || undefined } });
}

function searchMarket() {
  if (search.value.trim() === filters.value.q) return refresh();
  return setFilters(search.value, filters.value.purpose);
}

function clearSearch() {
  search.value = '';
  void setFilters('', filters.value.purpose);
  searchInput.value?.focus();
}

async function loadMore() {
  if (moreBusy.value || !data.value?.hasMore) return;
  const request = new AbortController();
  moreRequest = request;
  moreBusy.value = true;
  moreError.value = '';
  const current = data.value;
  try {
    const next = await fetchPage(request.signal, current.nextCursor);
    if (request.signal.aborted || !data.value) return;
    data.value = { ...next, items: mergePageItems(data.value.items, next.items, item => item.capabilityId) };
  } catch (error) {
    if (!request.signal.aborted) moreError.value = errorMessage(error);
  } finally {
    if (moreRequest === request) moreBusy.value = false;
  }
}

function accessText(mode?: string) {
  if (mode === 'ACCESS_REVIEW') return '权限待核实';
  if (mode === 'APPLICATION_KEY') return '需要申请授权';
  if (mode === 'PUBLIC') return '可直接调用';
  return '联系管理员开通';
}

function capabilityDetail(id: string) {
  return { path: '/capabilities/' + id, query: { q: filters.value.q || undefined, purpose: filters.value.purpose || undefined } };
}
</script>

<template>
  <section class="capability-market" aria-labelledby="market-title">
    <div class="market-heading">
      <h1 id="market-title">AI 能力市场</h1>
    </div>
    <div class="directory-toolbar">
      <div class="directory-tabs" role="group" aria-label="能力用途">
        <button v-for="category in categories" :key="category.value" type="button"
                :aria-pressed="category.value === filters.purpose" @click="setFilters(search, category.value)">
          {{ category.label }}
        </button>
      </div>
      <form class="directory-search" role="search" aria-label="能力搜索" @submit.prevent="searchMarket">
        <div class="directory-search-input">
          <Icon name="search" />
          <input ref="searchInput" v-model="search" aria-label="搜索能力" placeholder="按能力名称搜索" maxlength="100">
          <button v-if="search || filters.q" type="button" class="search-clear" aria-label="清除搜索" @click="clearSearch">×</button>
        </div>
        <button type="submit">搜索</button>
      </form>
    </div>
    <div class="directory-summary" aria-live="polite">
      <span v-if="filters.q">“{{ filters.q }}” 的搜索结果</span>
      <span v-if="data">{{ data.hasMore ? '已加载 ' : '' }}{{ data.items.length }} 项能力</span>
    </div>
    <RemoteState :loading="loading" :error="error" @retry="refresh">
      <div v-if="data?.items.length" class="directory-list">
        <div class="directory-columns" aria-hidden="true"><span>能力</span><span>提供方</span><span>正式调用</span><span>操作</span></div>
        <ul aria-label="能力列表">
          <li v-for="capability in data.items" :key="capability.capabilityId" class="directory-row">
            <div class="directory-entry">
              <span class="directory-icon" :data-type="capability.type"><Icon :name="capability.type" /></span>
              <span class="directory-identity">
                <strong>{{ capability.name }}</strong>
                <span>{{ capabilityPurposeSummary(capability) }}</span>
              </span>
            </div>
            <span class="directory-owner">{{ capability.ownerName || '能力提供者' }}</span>
            <span class="directory-access" :class="{ 'needs-review': capability.accessMode === 'ACCESS_REVIEW' }">{{ accessText(capability.accessMode) }}</span>
            <div class="directory-actions">
              <RouterLink v-if="capability.canTrial && capability.trialInterfaceId" class="button primary directory-try"
                :to="`/trial/${capability.capabilityId}/${capability.trialInterfaceId}`" :aria-label="'立即试用 ' + capability.name">立即试用</RouterLink>
              <RouterLink v-else-if="capability.canTrial" class="button directory-try"
                :to="capabilityDetail(capability.capabilityId)" :aria-label="'选择试用接口 ' + capability.name">选择试用接口</RouterLink>
              <span v-else-if="capability.trialPreparing" class="muted small" role="status">正在准备试用</span>
              <RouterLink class="directory-open" :to="capabilityDetail(capability.capabilityId)"
                :aria-label="'查看详情 ' + capability.name">
                <span>查看详情</span><Icon name="arrow" />
              </RouterLink>
            </div>
          </li>
        </ul>
      </div>
      <div v-else-if="data" class="panel empty directory-empty">
        <h2>{{ filters.q ? '没有找到符合条件的能力' : filters.purpose ? '这一类暂无已发布能力' : '暂无已发布能力' }}</h2>
        <button v-if="filters.q || filters.purpose" type="button" @click="setFilters('', '')">查看全部能力</button>
      </div>
      <div v-if="data?.hasMore" class="directory-more"><button type="button" :disabled="moreBusy" @click="loadMore">{{ moreBusy ? '正在加载…' : '加载更多' }}</button></div>
      <p v-if="moreError" class="error" role="alert">{{ moreError }}</p>
    </RemoteState>
  </section>
</template>
