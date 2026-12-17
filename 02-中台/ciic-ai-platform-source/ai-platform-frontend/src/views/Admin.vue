<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { api } from '../api';
import { isAdmin } from '../state';
import { useRemote } from '../useRemote';
import RemoteState from '../components/RemoteState.vue';

type Feature = { name: string; configured: boolean; state?: string; boundary: string };
type Organization = { organizationId: string; parentId: string | null; name: string };
type Directory = { version: number; syncedAt: string | null; organizations: Organization[] };

const features = useRemote(async signal => {
  const result = await api<{ features: Feature[] }>('/platform/features', { signal });
  if (!Array.isArray(result?.features)) throw new Error('Invalid feature list');
  return result.features;
}, { formatError: () => '暂时无法查看功能状态，请重新加载。' });
const directory = useRemote(async signal => {
  const result = await api<Directory>('/organizations', { signal });
  if (!Array.isArray(result?.organizations)) throw new Error('Invalid organization directory');
  return result;
}, { formatError: () => '暂时无法查看组织目录，请重新加载。' });
onMounted(() => {
  if (!isAdmin.value) return;
  void features.load();
  void directory.load();
});

const featureStates: Record<string, string> = {
  DEPLOYMENT_MANAGED: '由部署配置维护',
  DEFERRED: '暂未开放',
  FRONTEND_ACCEPTANCE_PENDING: '待验证页面效果',
};
function featureState(feature: Feature) {
  return feature.configured ? '已配置，运行状态未在此核验' : featureStates[feature.state ?? ''] ?? '尚未配置';
}
const formatter = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});
const syncTime = computed(() => {
  const value = directory.data.value?.syncedAt;
  const date = value ? new Date(value) : null;
  return date && Number.isFinite(date.valueOf()) ? formatter.format(date) : null;
});
const search = ref('');
const pageSize = 50;
const shown = ref(pageSize);
watch(search, () => { shown.value = pageSize; });
const organizationRows = computed(() => {
  const rows = directory.data.value?.organizations ?? [];
  const names = new Map(rows.map(row => [row.organizationId, row.name]));
  return rows.map(row => ({
    id: row.organizationId,
    name: row.name,
    parent: row.parentId ? names.get(row.parentId) : undefined,
    parentLabel: row.parentId ? names.get(row.parentId) ?? '上级组织不在当前目录' : '无上级组织',
  })).sort((a, b) => a.name.localeCompare(b.name, 'zh-CN') || a.parentLabel.localeCompare(b.parentLabel, 'zh-CN'));
});
const filtered = computed(() => {
  const term = search.value.trim().toLocaleLowerCase();
  return term ? organizationRows.value.filter(row => [row.name, row.parent].some(name => name?.toLocaleLowerCase().includes(term)))
    : organizationRows.value;
});
</script>

<template>
  <div class="head">
    <div><h1>平台管理</h1><p class="muted">查看治理功能的配置状态，以及集团同步的组织目录。</p></div>
    <div v-if="isAdmin" class="actions">
      <RouterLink class="button" to="/admin/resources?section=governance">共享治理</RouterLink>
      <RouterLink class="button" to="/admin/resources?section=capture">采集服务</RouterLink>
    </div>
  </div>
  <div v-if="!isAdmin" class="notice warn">需要平台管理员权限。</div>
  <template v-else>
    <section class="panel" aria-labelledby="admin-features-title">
      <h2 id="admin-features-title">治理功能与依赖</h2>
      <p class="muted">这里显示功能是否已配置，不能代替运行检查。</p>
      <RemoteState :loading="features.loading.value" :error="features.error.value" @retry="features.load">
        <div v-if="features.data.value?.length" class="table-wrap">
          <table>
            <thead><tr><th scope="col">功能</th><th scope="col">配置状态</th><th scope="col">使用说明</th></tr></thead>
            <tbody>
              <tr v-for="feature in features.data.value" :key="feature.name">
                <td>{{ feature.name }}</td>
                <td><span class="tag" :class="{warn: !feature.configured && !featureStates[feature.state ?? '']}">{{ featureState(feature) }}</span></td>
                <td>{{ feature.boundary }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else-if="features.data.value" class="muted">暂无可查看的功能状态。</p>
      </RemoteState>
    </section>
    <section class="panel" aria-labelledby="admin-organizations-title">
      <h2 id="admin-organizations-title">组织目录</h2>
      <p class="muted">来自集团组织系统。此处只能查看；如需修改组织信息，请在集团组织系统处理。</p>
      <RemoteState :loading="directory.loading.value" :error="directory.error.value" @retry="directory.load">
        <template v-if="directory.data.value">
          <p v-if="directory.data.value.version === 0" class="notice">尚未收到集团组织数据</p>
          <template v-else>
            <p class="muted">最近同步（北京时间）：<time v-if="syncTime" :datetime="directory.data.value.syncedAt ?? undefined">{{ syncTime }}</time><span v-else>未提供</span></p>
            <p v-if="!organizationRows.length" class="notice">当前同步结果没有组织记录</p>
            <template v-else>
              <label class="field organization-search">搜索组织<input v-model="search" type="search" placeholder="输入组织或上级组织名称"></label>
              <p class="small muted" role="status">{{ filtered.length === organizationRows.length ? `共 ${organizationRows.length} 个组织` : `找到 ${filtered.length} 个，共 ${organizationRows.length} 个组织` }}</p>
              <p v-if="!filtered.length" class="muted">没有匹配的组织</p>
              <div v-else class="table-wrap">
                <table>
                  <thead><tr><th scope="col">组织名称</th><th scope="col">上级组织</th></tr></thead>
                  <tbody><tr v-for="row in filtered.slice(0, shown)" :key="row.id"><td>{{ row.name }}</td><td>{{ row.parentLabel }}</td></tr></tbody>
                </table>
              </div>
              <p v-if="filtered.length > shown"><button @click="shown += pageSize">显示更多组织</button></p>
            </template>
          </template>
        </template>
      </RemoteState>
    </section>
    <section class="panel">
      <h2>平台任务</h2>
      <div class="actions">
        <RouterLink to="/reviews">处理首次发布审核</RouterLink>
        <RouterLink to="/observations">查询全平台调用与用量</RouterLink>
        <RouterLink to="/upstreams">管理共享服务</RouterLink>
        <RouterLink to="/admin/resources">服务与运行设置</RouterLink>
      </div>
    </section>
  </template>
</template>

<style scoped>
.organization-search { max-width: 320px; }
</style>
