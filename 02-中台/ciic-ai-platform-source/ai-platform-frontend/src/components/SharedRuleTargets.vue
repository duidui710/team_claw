<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { api, errorMessage } from '../api';

type Dimension = 'ingress' | 'domain' | 'service';
type Option = { name: string; label: string };
type Route = { name: string; internal?: boolean; paths?: { host: string; path: string }[] };
const props = defineProps<{ modelValue: Partial<Record<Dimension, string[]>>; routes: Route[] }>();
const emit = defineEmits<{ 'update:modelValue': [value: typeof props.modelValue] }>();
const registeredDomains = ref<Option[]>([]);
const services = ref<Option[]>([]);
const messages = ref<string[]>([]);
const loading = ref(false);

const options = computed<Record<Dimension, Option[]>>(() => {
  const routes = props.routes.filter(route => !route.internal && !route.name.startsWith('platform-trial-'));
  const domains = new Set([
    ...registeredDomains.value.map(domain => domain.name),
    ...routes.flatMap(route => route.paths?.map(path => path.host) || []),
  ]);
  return {
    ingress: routes.map(route => ({ name: route.name, label: route.paths?.length
      ? [...new Set(route.paths.map(path => path.path))].join(' / ') + ` · ${route.name}` : route.name })),
    domain: [...domains].filter(name => name && !name.startsWith('*.') && name !== 'higress-default-domain')
      .sort().map(name => ({ name, label: name })),
    service: services.value,
  };
});
const groups: { key: Dimension; title: string; prompt: string }[] = [
  { key: 'ingress', title: '接口', prompt: '添加接口' },
  { key: 'domain', title: '域名', prompt: '添加域名' },
  { key: 'service', title: '上游服务', prompt: '添加上游服务' },
];

async function load() {
  loading.value = true;
  const [domains, nodes] = await Promise.allSettled([
    api<{ items: Option[] }>('/platform/gateway/configurations/domains'),
    api<{ items: Option[] }>('/platform/gateway/configurations/services'),
  ]);
  messages.value = [];
  if (domains.status === 'fulfilled') registeredDomains.value = domains.value.items;
  else messages.value.push('部分域名暂时无法读取。' + errorMessage(domains.reason));
  if (nodes.status === 'fulfilled') services.value = nodes.value.items.map(service => ({ name: service.name, label: service.name }));
  else messages.value.push('上游服务暂时无法读取。' + errorMessage(nodes.reason));
  loading.value = false;
}
onMounted(load);

function label(key: Dimension, name: string) {
  return options.value[key].find(option => option.name === name)?.label || name;
}
function add(key: Dimension, event: Event) {
  const picker = event.target as HTMLSelectElement;
  if (picker.value) emit('update:modelValue', { ...props.modelValue, [key]: [...(props.modelValue[key] || []), picker.value] });
  picker.value = '';
}
function remove(key: Dimension, name: string) {
  const next = { ...props.modelValue };
  const remaining = (next[key] || []).filter(current => current !== name);
  if (remaining.length) next[key] = remaining;
  else delete next[key];
  emit('update:modelValue', next);
}
</script>

<template>
  <fieldset class="rule-targets">
    <legend>生效条件</legend>
    <p class="small muted">至少选一个目标。接口、域名和上游服务之间同时匹配，同类目标满足任一项即可。同类型多条规则命中时，所选类别更多的规则优先。</p>
    <div v-for="group in groups" :key="group.key" class="target-group">
      <label class="field">{{ group.title }}
        <select :aria-label="group.prompt" @change="add(group.key, $event)">
          <option value="">{{ group.prompt }}</option>
          <option v-for="option in options[group.key].filter(item => !modelValue[group.key]?.includes(item.name))"
            :key="option.name" :value="option.name">{{ option.label }}</option>
        </select>
      </label>
      <ul v-if="modelValue[group.key]?.length" class="targets" :aria-label="'已选' + group.title">
        <li v-for="name in modelValue[group.key]" :key="name">
          {{ label(group.key, name) }}
          <button type="button" :aria-label="'移除 ' + name" @click="remove(group.key, name)">×</button>
        </li>
      </ul>
    </div>
    <p v-if="loading" class="small muted" role="status">正在读取可选目标…</p>
    <div v-if="messages.length" class="notice" role="status">
      <p v-for="message in messages" :key="message">{{ message }}</p>
      <button type="button" :disabled="loading" @click="load">重读可选目标</button>
    </div>
  </fieldset>
</template>

<style scoped>
.rule-targets { border: 1px solid #dce6eb; border-radius: 8px; padding: 12px 16px; margin: 14px 0; min-width: 0; }
legend { padding: 0 5px; font-weight: 600; color: #243d4c; }
.target-group { margin: 12px 0; }
.target-group label { margin-bottom: 4px; }
.targets { list-style: none; padding: 0; margin: 6px 0 0; display: grid; gap: 4px; }
.targets li { display: flex; justify-content: space-between; align-items: center; gap: 6px; padding: 4px 8px; background: #f1f5f7; overflow-wrap: anywhere; }
.targets button { padding: 0 6px; }
</style>
