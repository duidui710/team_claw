<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { api, command, errorMessage } from '../api';
import { installedPolicyPresentation, type PolicyMenuItem } from '../policyNavigation';
import { useRemote } from '../useRemote';
import { refreshOnReturn } from '../refresh-on-return';
import { notify } from '../state';
import {
  directPolicyNames, finishRuleMutation, listRouteRules, openRoutePolicy, routePluginPath,
  type LiveGovernance, type LiveRule, type RouteRule,
} from '../routeGovernance';
import Modal from './Modal.vue';
import InheritedGovernance from './InheritedGovernance.vue';
import NativePluginFields from './NativePluginFields.vue';
import PolicyEditor from './PolicyEditor.vue';
import RemoteState from './RemoteState.vue';

const props = defineProps<{ target: string; name: string; path: string; protocol: string }>();
const emit = defineEmits<{ connection: [] }>();
const rules = useRemote(signal => listRouteRules(props.target, signal), { retainData: true });
let stopRefresh = () => {};
onMounted(() => {
  void rules.load();
  stopRefresh = refreshOnReturn(document, window, rules.load, () => !rules.loading.value && !document.querySelector('[role="dialog"]'));
});
onUnmounted(() => stopRefresh());
const rows = computed(() => rules.data.value?.items ?? []);
const bindings = computed(() => {
  const result: Record<string, RouteRule> = {};
  for (const row of rows.value) {
    if (row.managementMode !== 'BUSINESS_POLICY' || !row.policyField || row.editTarget !== props.target || !row.editable) continue;
    if (!result[row.policyField] || row.enabled) result[row.policyField] = row;
  }
  return result;
});

function entry(row: RouteRule | undefined): LiveRule {
  const enabled = row?.enabled === true;
  const configured = row?.configured && row.runtimeState !== 'NOT_DEPLOYED';
  const inherited = enabled && ['GLOBAL', 'DOMAIN', 'SERVICE'].includes(row?.configurationOrigin ?? '');
  return {
    enabled,
    state: inherited ? '继承' : enabled ? '已启用' : configured ? '已停用' : '未设置',
    scope: inherited ? '来自共享治理，对命中条件的调用生效' : undefined,
    headersAndQueryOnly: row?.headersAndQueryOnly,
  };
}
const statistics = computed(() => props.protocol === 'MODEL' ? rows.value.find(row => row.name === 'ai-statistics') : undefined);
const live = computed<LiveGovernance>(() => {
  const entries: Record<string, LiveRule> = {};
  for (const [key, name] of directPolicyNames) entries[key] = entry(bindings.value[key] || rows.value.find(row => row.name === name));
  for (const [key, row] of Object.entries(bindings.value)) entries[key] = entry(row);
  const extraRules: PolicyMenuItem[] = statistics.value ? [{
    ...installedPolicyPresentation('ai-statistics'), key: 'ai-statistics', title: '模型用量统计',
    scope: '当前模型接口，按供应方实际返回的字段提取用量', current: entry(statistics.value).enabled,
    state: entry(statistics.value).state,
  }] : [];
  return { entries, extraRules, openExtra: openStatistics, load: key => openRoutePolicy(props.target, key, bindings.value[key]) };
});

const settings = ref<any>();
const version = ref<string>();
const showStatistics = ref(false);
const statisticsError = ref('');
const busy = ref(false);
const statisticsPath = () => routePluginPath(props.target, 'ai-statistics');
async function openStatistics() {
  showStatistics.value = true;
  statisticsError.value = '';
  settings.value = undefined;
  try {
    const view = await api(statisticsPath());
    settings.value = view.editableConfiguration;
    version.value = view.configurationVersion;
  } catch (reason) {
    statisticsError.value = errorMessage(reason);
  }
}
async function saveStatistics() {
  busy.value = true;
  statisticsError.value = '';
  try {
    await finishRuleMutation(await command(statisticsPath(), { configuration: settings.value }, version.value, 'PUT'));
    showStatistics.value = false;
    await refresh();
  } catch (reason) {
    statisticsError.value = errorMessage(reason);
  } finally {
    busy.value = false;
  }
}
async function refresh() {
  await rules.load();
  notify(rules.error.value ? '规则已保存，暂时无法读取最新状态。' : '规则已保存。');
}
</script>

<template>
  <RemoteState :loading="rules.loading.value && !rules.data.value" :error="rules.error.value" @retry="rules.load">
    <PolicyEditor v-if="rules.data.value" :model-value="{ key: name, path }" :protocol="protocol" :live="live"
      @navigate="emit('connection')" @saved="refresh">
      <template #scope-actions>
        <RouterLink to="/admin/resources?section=governance">共享治理</RouterLink>
        <button type="button" :disabled="rules.loading.value" @click="rules.load">读取最新规则</button>
      </template>
    </PolicyEditor>
    <InheritedGovernance :target="target"/>
  </RemoteState>
  <Modal v-if="showStatistics" title="模型用量统计" @close="!busy && (showStatistics = false)">
    <p class="small muted">作用于当前模型接口。从供应方响应提取用量，可在调用与用量中查看。</p>
    <form v-if="settings" @submit.prevent="saveStatistics">
      <fieldset :disabled="busy">
        <label class="check"><input v-model="settings.enabled" type="checkbox">启用模型用量统计</label>
        <NativePluginFields name="ai-statistics" v-model="settings.settings" :enabled="settings.enabled" />
        <button type="submit" class="primary">{{ busy ? '正在保存…' : '保存规则' }}</button>
      </fieldset>
    </form>
    <p v-else-if="!statisticsError" role="status">正在读取当前规则…</p>
    <p v-if="statisticsError" class="error" role="alert">{{ statisticsError }}</p>
  </Modal>
</template>

<style scoped>fieldset{border:0;padding:0;min-width:0}</style>
