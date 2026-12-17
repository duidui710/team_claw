<script setup lang="ts">
import { onMounted, onScopeDispose, ref } from 'vue';
import { useRouter } from 'vue-router';
import { api, command, errorMessage, query, type Page } from '../api';
import { useRemote } from '../useRemote';
import Modal from '../components/Modal.vue';
import RemoteState from '../components/RemoteState.vue';
import Status from '../components/Status.vue';

const router = useRouter();
const name = ref('');
const search = ref('');
const submittedSearch = ref('');
const show = ref(false);
const creating = ref(false);
const formError = ref('');
const moreError = ref('');
const loadingMore = ref(false);
let nextPage: AbortController | undefined;
const r = useRemote(signal => api<Page>('/applications/page?' + query({ q: submittedSearch.value, limit: 30 }), { signal }));

function cancelPagination() {
  nextPage?.abort();
  nextPage = undefined;
  loadingMore.value = false;
  moreError.value = '';
}
function load() {
  cancelPagination();
  return r.load();
}
function submitSearch() {
  submittedSearch.value = search.value.trim();
  return load();
}
function clearSearch() {
  search.value = '';
  return submitSearch();
}
onMounted(load);
onScopeDispose(cancelPagination);

function openCreate() {
  name.value = '';
  formError.value = '';
  show.value = true;
}
function closeCreate() {
  if (!creating.value) show.value = false;
}
async function create() {
  if (creating.value || !name.value.trim()) return;
  creating.value = true;
  formError.value = '';
  try {
    const app = await command<{ applicationId: string }>('/applications', { name: name.value.trim() });
    show.value = false;
    await router.push('/applications/' + app.applicationId);
  } catch (e) {
    formError.value = errorMessage(e);
  } finally {
    creating.value = false;
  }
}
async function more() {
  const current = r.data.value;
  if (r.loading.value || loadingMore.value || !current?.hasMore || !current.nextCursor) return;
  const request = new AbortController();
  nextPage = request;
  loadingMore.value = true;
  moreError.value = '';
  try {
    const page = await api<Page>('/applications/page?' + query({ q: submittedSearch.value, limit: 30, cursor: current.nextCursor }), { signal: request.signal });
    if (nextPage !== request || r.data.value !== current) return;
    const seen = new Set(current.items.map(item => item.applicationId));
    current.items.push(...page.items.filter(item => !seen.has(item.applicationId)));
    current.nextCursor = page.nextCursor;
    current.hasMore = page.hasMore;
  } catch (e) {
    if (nextPage === request) moreError.value = errorMessage(e);
  } finally {
    if (nextPage === request) {
      loadingMore.value = false;
      nextPage = undefined;
    }
  }
}
</script>

<template>
  <div class="head">
    <div><h1>我的应用</h1><p class="muted">维护应用 Key、接口授权和协作者</p></div>
    <button class="primary" @click="openCreate">新建应用</button>
  </div>
  <form class="toolbar app-search" role="search" aria-label="应用搜索" @submit.prevent="submitSearch">
    <input v-model="search" type="search" aria-label="搜索应用" placeholder="按应用名称搜索" maxlength="100">
    <button type="submit">搜索</button>
  </form>
  <RemoteState :loading="r.loading.value" :error="r.error.value" @retry="load">
    <section v-if="r.data.value?.items.length" class="panel table-wrap">
      <table>
        <thead><tr><th>应用名称</th><th>状态</th><th>生效 Key</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="app in r.data.value.items" :key="app.applicationId">
            <td><RouterLink :to="'/applications/'+app.applicationId">{{ app.name }}</RouterLink><small class="mono">{{ app.applicationId }}</small></td>
            <td><Status :value="app.status"/></td>
            <td>{{ app.hasActiveCredential ? '已配置' : '未配置' }}</td>
            <td><RouterLink :to="'/applications/'+app.applicationId">管理应用</RouterLink></td>
          </tr>
        </tbody>
      </table>
      <div v-if="r.data.value.hasMore" class="app-pagination" :aria-busy="loadingMore">
        <p v-if="moreError" class="error" role="alert">没有加载到更多应用：{{ moreError }}</p>
        <button type="button" :disabled="loadingMore" @click="more">{{ loadingMore ? '正在加载…' : moreError ? '重试加载更多' : '加载更多' }}</button>
      </div>
    </section>
    <section v-else-if="r.data.value" class="panel app-empty">
      <h2>{{ submittedSearch ? '没有匹配的应用' : '还没有应用' }}</h2>
      <p class="muted">{{ submittedSearch ? '可以换一个关键词继续搜索' : '创建应用后，即可为它申请接口授权' }}</p>
      <button v-if="submittedSearch" type="button" @click="clearSearch">清除搜索</button>
    </section>
  </RemoteState>
  <Modal v-if="show" title="新建应用" :dismissible="!creating" @close="closeCreate">
    <form @submit.prevent="create">
      <label class="field">应用名称<input v-model="name" required maxlength="100" placeholder="填写业务应用名称" :disabled="creating"></label>
      <p class="small muted">应用可独立管理接口授权、使用记录和 Key</p>
      <p v-if="formError" class="error" role="alert">{{ formError }}</p>
      <div class="actions">
        <button type="button" :disabled="creating" @click="closeCreate">取消</button>
        <button type="submit" class="primary" :disabled="creating||!name.trim()">{{ creating ? '创建中…' : '创建应用' }}</button>
      </div>
    </form>
  </Modal>
</template>

<style scoped>
.app-search input { width:min(300px,100%); }
.app-pagination { margin-top:12px; }
.app-empty { padding:24px; }
.app-empty p { margin:0 0 8px; }
</style>
