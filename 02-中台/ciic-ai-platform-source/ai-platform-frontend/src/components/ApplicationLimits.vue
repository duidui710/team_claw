<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { api, errorMessage, query, type Page } from '../api';

const props = defineProps<{ capabilityId: string; interfaceKey: string; modelValue: any; readonly?: boolean }>();
const emit = defineEmits<{ 'update:modelValue': [value: any] }>();
const apps = ref<any[]>([]);
const app = ref('');
const values = ref<Record<string, string>>({});
const loading = ref(false);
const error = ref('');
const fields = computed(() => [
  { key:'requestsPerMinute', label:'每分钟请求数' },
  { key:'requestsPerDay', label:'每天请求数' },
  ...(props.modelValue.protocol === 'MODEL' ? [
    { key:'tokensPerMinute', label:'每分钟 Token 数' },
    { key:'tokensPerDay', label:'每天 Token 数' },
  ] : []),
]);
const defaults = computed(() => props.modelValue.trafficLimits);
const overrides = computed<Record<string, Record<string, number>>>(() => defaults.value?.applicationOverrides || {});
const hasDefaults = computed(() => fields.value.some(field => defaults.value?.[field.key]));

let request = 0;
watch(() => [props.capabilityId, props.interfaceKey], async () => {
  const seq = ++request;
  apps.value = [];
  error.value = '';
  loading.value = true;
  try {
    const [grants, interfaces] = await Promise.all([
      api<Page>('/grants/page?' + query({ capabilityId:props.capabilityId, limit:100 })),
      api<any[]>('/capabilities/' + props.capabilityId + '/interfaces'),
    ]);
    if (seq !== request) return;
    const iface = interfaces.find(i => i.key === props.interfaceKey);
    apps.value = grants.items.filter(g => iface && g.interfaceIds.includes(iface.interfaceId)
      && ['ACTIVE','APPLYING','REQUESTED'].includes(g.state));
    app.value = apps.value[0]?.applicationId || '';
    choose();
  } catch (reason) {
    if (seq === request) error.value = errorMessage(reason);
  } finally {
    if (seq === request) loading.value = false;
  }
}, { immediate:true });

function choose() {
  const configuration = overrides.value[app.value];
  values.value = Object.fromEntries(fields.value.map(field => [field.key, String(configuration?.[field.key] ?? '')]));
}

function save(remove = false) {
  error.value = '';
  if (props.readonly || !app.value || !hasDefaults.value) return;
  try {
    const nextOverrides = { ...overrides.value };
    if (remove) delete nextOverrides[app.value];
    else {
      const value: Record<string, number> = {};
      for (const { key } of fields.value) {
        if (!values.value[key]) continue;
        const amount = Number(values.value[key]);
        if (!Number.isInteger(amount) || amount < 1 || amount > 1000000000) throw Error('限额须为 1 至 10 亿的整数。');
        value[key] = amount;
      }
      if (!Object.keys(value).length) throw Error('请至少填写一项差异限额。');
      if ((value.requestsPerMinute && value.requestsPerDay) || (value.tokensPerMinute && value.tokensPerDay)) {
        throw Error('每类限额请选择分钟或天，两者选一。');
      }
      nextOverrides[app.value] = value;
    }
    const limits = { ...defaults.value };
    if (Object.keys(nextOverrides).length) limits.applicationOverrides = nextOverrides;
    else delete limits.applicationOverrides;
    emit('update:modelValue', { ...props.modelValue, trafficLimits:limits });
    if (remove) values.value = Object.fromEntries(fields.value.map(field => [field.key, '']));
  } catch (reason) {
    error.value = errorMessage(reason);
  }
}

function applicationLabel(id:string) {
  return apps.value.find(row=>row.applicationId===id)?.applicationName || id;
}
</script>
<template>
  <section class="panel limits-panel">
    <h2>按使用方单独限额</h2>
    <p class="muted">按应用和当前接口分别计数。留空的类别沿用接口默认值，保存修订并发布后生效。</p>
    <p v-if="!hasDefaults" class="notice">请先在「治理规则 → 调用限额」设置默认限额。</p>
    <p v-if="loading" role="status" class="muted">正在读取使用方…</p>
    <p v-else-if="!apps.length && !error" class="muted">此接口暂无已授权或待审批的应用。</p>
    <fieldset v-else-if="apps.length" :disabled="readonly || !hasDefaults">
      <label class="field">使用方应用<select v-model="app" @change="choose">
        <option v-for="row in apps" :key="row.applicationId" :value="row.applicationId">{{ row.applicationName || row.applicationId }}</option>
      </select></label>
      <div class="grid two">
        <label v-for="field in fields" :key="field.key" class="field">{{ field.label }}
          <input v-model="values[field.key]" type="number" min="1" max="1000000000" :placeholder="String(defaults?.[field.key] ?? '沿用默认')">
        </label>
      </div>
      <div class="actions">
        <button type="button" class="primary" @click="save()">保存到接口草稿</button>
        <button type="button" :disabled="!overrides[app]" @click="save(true)">恢复默认限额</button>
      </div>
    </fieldset>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <div v-if="Object.keys(overrides).length" class="table-wrap">
      <table>
        <thead><tr><th>单独设置的应用</th><th>限额</th></tr></thead>
        <tbody><tr v-for="(limits, id) in overrides" :key="id">
          <td>{{ applicationLabel(id) }}</td>
          <td>{{ fields.filter(field => limits[field.key] !== undefined).map(field => field.label + ' ' + limits[field.key]).join('、') }}</td>
        </tr></tbody>
      </table>
    </div>
  </section>
</template>
<style scoped>.limits-panel .table-wrap { margin-top:16px }</style>
