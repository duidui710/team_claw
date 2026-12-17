<script setup lang="ts">
import { computed, ref } from 'vue';

type Kind = 'string' | 'number' | 'boolean' | 'object' | 'array' | 'null';
const props = defineProps<{ modelValue?: unknown; label: string; objectOnly?: boolean; optional?: boolean; allowedTypes?: readonly Kind[] }>();
const emit = defineEmits<{ 'update:modelValue': [value: unknown] }>();
const name = ref('');
const error = ref('');
const labels: Record<Kind, string> = { string: '文本', number: '数值', boolean: '是 / 否', object: '对象', array: '列表', null: '空值' };
const kind = computed<Kind>(() => {
  if (props.modelValue === undefined) return props.objectOnly ? 'object' : 'string';
  if (props.modelValue === null) return 'null';
  return Array.isArray(props.modelValue) ? 'array' : typeof props.modelValue as Kind;
});
const entries = computed(() => kind.value === 'object' ? Object.entries(props.modelValue || {}) : []);
const rows = computed(() => Array.isArray(props.modelValue) ? props.modelValue : []);
const masked = (value: unknown) => value === '[已隐藏凭据]';
const containsMasked = (value: unknown): boolean => masked(value) || (!!value && typeof value === 'object' && Object.values(value).some(containsMasked));
const choices = computed(() => Object.entries(labels).filter(([type]) => !props.allowedTypes || props.allowedTypes.includes(type as Kind)));

function choose(value: Kind) {
  const defaults: Record<Kind, unknown> = { string: '', number: 0, boolean: false, object: {}, array: [], null: null };
  emit('update:modelValue', defaults[value]);
  error.value = '';
}

function update(key: string, value: unknown) {
  emit('update:modelValue', { ...Object.fromEntries(entries.value), [key]: value });
}

function add() {
  const key = name.value.trim();
  if (!key || entries.value.some(([current]) => current === key)) {
    error.value = '请填写尚未使用的字段名。';
    return;
  }
  update(key, '');
  error.value = '';
  name.value = '';
}

function rename(key: string, event: Event) {
  const input = event.target as HTMLInputElement;
  const next = input.value.trim();
  if (next === key) return;
  if (!next || entries.value.some(([current]) => current === next)) {
    input.value = key;
    error.value = '字段名须非空且不能重复。';
    return;
  }
  error.value = '';
  emit('update:modelValue', Object.fromEntries(entries.value.map(([current, value]) => [current === key ? next : current, value])));
}

function updateRow(index: number, value: unknown) {
  emit('update:modelValue', rows.value.map((item, i) => i === index ? value : item));
}

function setNumber(event: Event) {
  const input = event.target as HTMLInputElement;
  if (Number.isFinite(input.valueAsNumber)) emit('update:modelValue', input.valueAsNumber);
  else input.value = String(props.modelValue ?? 0);
}
</script>

<template>
  <div class="value-editor">
    <div v-if="!objectOnly" class="value-type">
      <select :aria-label="label + '的数据类型'" :value="modelValue === undefined ? '' : kind" :disabled="containsMasked(modelValue)"
              @change="choose(($event.target as HTMLSelectElement).value as Kind)">
        <option value="" disabled>选择类型</option>
        <option v-for="[type, text] in choices" :key="type" :value="type">{{ text }}</option>
      </select>
    </div>
    <template v-if="kind === 'object'">
      <div v-for="[key, value] in entries" :key="key" class="value-row">
        <div class="value-row-head">
          <input :aria-label="'字段名 ' + key" :value="key" maxlength="256" :disabled="containsMasked(value)" @change="rename(key, $event)">
          <button type="button" :aria-label="'移除字段 ' + key" :disabled="containsMasked(value)" @click="emit('update:modelValue', Object.fromEntries(entries.filter(([current]) => current !== key)))">移除</button>
        </div>
        <StructuredValue :model-value="value" :label="key" @update:model-value="update(key, $event)" />
      </div>
      <div class="value-row-head add-field">
        <input v-model="name" :aria-label="label + '的新字段名'" placeholder="字段名称，例如 message" maxlength="256" @keydown.enter.prevent="add">
        <button type="button" @click="add">添加字段</button>
      </div>
      <p v-if="optional && !entries.length" class="small muted">{{ modelValue === undefined ? '当前没有自定义字段。' : '当前值为空对象。' }}</p>
    </template>
    <template v-else-if="kind === 'array'">
      <div v-for="(item, index) in rows" :key="index" class="value-row">
        <div class="value-row-head"><strong>第 {{ index + 1 }} 项</strong><button type="button" :disabled="containsMasked(rows)" @click="emit('update:modelValue', rows.filter((_, i) => i !== index))">移除</button></div>
        <StructuredValue :model-value="item" :label="label + '第' + (index + 1) + '项'" @update:model-value="updateRow(index, $event)" />
      </div>
      <button type="button" :disabled="containsMasked(rows)" @click="emit('update:modelValue', [...rows, ''])">添加一项</button>
    </template>
    <input v-else-if="kind === 'number'" :aria-label="label" type="number" step="any" :value="modelValue as number" @change="setNumber">
    <select v-else-if="kind === 'boolean'" :aria-label="label" :value="String(modelValue)" @change="emit('update:modelValue', ($event.target as HTMLSelectElement).value === 'true')"><option value="true">是</option><option value="false">否</option></select>
    <textarea v-else-if="kind === 'string'" :aria-label="label" :value="modelValue as string" :disabled="masked(modelValue)" rows="2" @input="emit('update:modelValue', ($event.target as HTMLTextAreaElement).value)" />
    <button v-if="optional && modelValue !== undefined" type="button" class="clear-value" :disabled="containsMasked(modelValue)" @click="emit('update:modelValue', undefined)">取消自定义</button>
    <small v-if="error" class="error" role="alert">{{ error }}</small>
  </div>
</template>

<style scoped>
.value-editor { display:grid; gap: 9px; min-width: 0; }
.value-editor textarea { min-height: 50px; font: inherit; }
.value-row { border: 1px solid var(--line); border-left-width: 2px; border-radius: 5px; padding: 10px; display:grid; gap:8px; min-width:0; }
.value-row-head { display:flex; align-items:center; justify-content:space-between; gap:8px; }
.value-row-head input { flex:1; width:0; min-width:0; }
.value-row-head button { flex-shrink:0; }
.add-field { margin-block: 3px; }
.value-type select, .clear-value { width:fit-content; }
</style>
