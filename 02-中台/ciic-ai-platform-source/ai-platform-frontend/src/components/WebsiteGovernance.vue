<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { listRouteRules } from '../routeGovernance';
import { websitePolicies } from '../websiteGovernance';
import { useRemote } from '../useRemote';
import Modal from './Modal.vue';
import WebsiteRuleEditor from './WebsiteRuleEditor.vue';

const props = defineProps<{ routes: any[] }>();
const target = ref('');
const selected = ref('');
const routes = computed(() => props.routes.filter(route => !route.internal && !route.name.startsWith('mcp-server-') &&
  !route.name.startsWith('ai-route-') && route.paths?.length));
const rules = useRemote(signal => listRouteRules(target.value, signal));
watch(target, () => {
  selected.value = '';
  if (target.value) void rules.load();
});
function current(plugin: string) {
  const row = rules.data.value?.items.find(item => item.name === plugin);
  return row?.enabled === true ? '已启用' : row?.configured ? '已停用' : '未设置';
}
async function saved() {
  selected.value = '';
  await rules.load();
}
</script>

<template>
  <section class="panel">
    <h2>网页入口策略</h2>
    <label class="field">网页入口
      <select v-model="target" aria-label="网页入口">
        <option value="">请选择网站使用的入口</option>
        <option v-for="route in routes" :key="route.name" :value="route.name">{{ route.paths.map((p:any) => p.path).join('、') }}</option>
      </select>
    </label>
    <p v-if="target && rules.loading.value" role="status">正在读取规则…</p>
    <p v-else-if="target && rules.error.value" role="alert" class="error">{{rules.error.value}}</p>
    <ul v-else-if="target" class="website-rules">
      <li v-for="(policy, plugin) in websitePolicies" :key="plugin">
        <div><strong>{{ policy.title }}</strong><p class="small muted">{{ policy.scope }}</p></div>
        <span class="tag">{{ current(plugin) }}</span>
        <button type="button" :aria-label="'配置'+policy.title" @click="selected=plugin">配置</button>
      </li>
    </ul>
  </section>
  <Modal v-if="selected" :title="websitePolicies[selected]!.title" @close="selected=''">
    <WebsiteRuleEditor :target="target" :plugin="selected" @saved="saved"/>
  </Modal>
</template>

<style scoped>
.website-rules{padding:0;list-style:none}
.website-rules li{display:grid;grid-template-columns:minmax(0,1fr) auto auto;align-items:center;gap:8px;padding:12px 0;border-top:1px solid var(--line)}
.website-rules p{margin:4px 0 0}
</style>
