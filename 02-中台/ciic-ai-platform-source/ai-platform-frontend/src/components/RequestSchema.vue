<script setup lang="ts">
import { computed, ref } from 'vue';
import StructuredValue from './StructuredValue.vue';

const props = defineProps<{ modelValue?: Record<string, any>; label: string; root?: boolean; headers?: boolean }>();
const emit = defineEmits<{ 'update:modelValue': [value: Record<string, any> | undefined] }>();
const keyInput = ref('');
const error = ref('');
const schema = computed(() => props.modelValue || { type: 'object' });
const properties = computed<Record<string, Record<string, any>>>(() => schema.value.properties || {});
const required = computed<string[]>(() => schema.value.required || []);
const types = { string: '文本', integer: '整数', number: '数值', boolean: '是 / 否', object: '对象', array: '列表', null: '空值' };
const bounds = computed(() => {
  if (schema.value.type === 'string') return [['minLength', '最少字符'], ['maxLength', '最多字符']];
  if (schema.value.type === 'array') return [['minItems', '最少项数'], ['maxItems', '最多项数']];
  if (['number', 'integer'].includes(schema.value.type)) return [['minimum', '最小值'], ['maximum', '最大值']];
  return [];
});

function patch(changes: Record<string, unknown>) {
  const next = { ...schema.value, ...changes };
  emit('update:modelValue', Object.fromEntries(Object.entries(next).filter(([, value]) => value !== undefined)));
}

function changeType(value: string) {
  const previous = schema.value;
  const sameNumber = ['number', 'integer'].includes(value) && ['number', 'integer'].includes(previous.type);
  patch({ type: value, properties: undefined, items: undefined, required: undefined, additionalProperties: undefined,
    minLength: undefined, maxLength: undefined, minItems: undefined, maxItems: undefined,
    minimum: sameNumber ? previous.minimum : undefined, maximum: sameNumber ? previous.maximum : undefined });
}

function newKey(value: string) {
  const key = props.headers ? value.trim().toLowerCase() : value.trim();
  if (!key || Object.hasOwn(properties.value, key) || (props.headers && !/^[a-z0-9!#$%&'*+.^_`|~-]{1,128}$/.test(key))) {
    error.value = props.headers ? '请填写未使用的有效请求头名称。' : '请填写尚未使用的字段名。';
    return '';
  }
  error.value = '';
  return key;
}

function add() {
  const key = newKey(keyInput.value);
  if (!key) return;
  patch({ properties: { ...properties.value, [key]: { type: 'string' } } });
  keyInput.value = '';
}

function changeKey(current: string, event: Event) {
  const input = event.target as HTMLInputElement;
  if (input.value.trim() === current) return;
  const key = newKey(input.value);
  if (!key) { input.value = current; return; }
  patch({ properties: Object.fromEntries(Object.entries(properties.value).map(([name, value]) => [name === current ? key : name, value])),
    required: schema.value.required?.map((name: string) => name === current ? key : name) });
}

function remove(key: string) {
  patch({ properties: Object.fromEntries(Object.entries(properties.value).filter(([name]) => name !== key)),
    required: schema.value.required?.filter((name: string) => name !== key) });
}

function setRequired(key: string, checked: boolean) {
  patch({ required: checked ? [...new Set([...required.value, key])] : required.value.filter(name => name !== key) });
}

function setBound(key: string, event: Event) {
  const input = event.target as HTMLInputElement;
  if (!input.validity.valid) {
    error.value = '请填写有效的边界值。';
    input.value = String(schema.value[key] ?? '');
    return;
  }
  error.value = '';
  patch({ [key]: input.value === '' ? undefined : input.valueAsNumber });
}
</script>

<template>
  <div class="schema-editor" :aria-label="label">
    <template v-if="root && !modelValue">
      <button type="button" @click="emit('update:modelValue', { type: 'object' })">设置{{ label }}</button>
    </template>
    <template v-else>
      <label v-if="!root" class="field schema-type">数据类型
        <select :aria-label="label + '的数据类型'" :value="schema.type" @change="changeType(($event.target as HTMLSelectElement).value)">
          <option v-for="(text, key) in types" :key="key" :value="key">{{ text }}</option>
        </select>
      </label>
      <template v-if="schema.type === 'object'">
        <div v-for="(value, key) in properties" :key="key" class="schema-field">
          <div class="schema-field-head">
            <input :aria-label="'字段名 ' + key" :value="key" maxlength="128" @change="changeKey(String(key), $event)">
            <label><input type="checkbox" :aria-label="key + '必填'" :checked="required.includes(String(key))" @change="setRequired(String(key), ($event.target as HTMLInputElement).checked)"> 必填</label>
            <button type="button" :aria-label="'移除字段 ' + key" @click="remove(String(key))">移除</button>
          </div>
          <RequestSchema :model-value="value" :label="String(key)" @update:model-value="patch({ properties: { ...properties, [key]: $event } })" />
        </div>
        <div class="schema-field-head">
          <input v-model="keyInput" :aria-label="label + '名称'" :placeholder="headers ? '例如 content-type' : '例如 orderId'" maxlength="128" @keydown.enter.prevent="add">
          <button type="button" @click="add">添加校验字段</button>
        </div>
        <label class="check"><input type="checkbox" :checked="schema.additionalProperties === false" @change="patch({ additionalProperties: ($event.target as HTMLInputElement).checked ? false : undefined })"> 拒绝未列出的字段</label>
      </template>
      <template v-if="schema.type === 'array'">
        <div v-if="schema.items" class="schema-field"><strong>列表元素</strong><RequestSchema :model-value="schema.items" label="列表元素" @update:model-value="patch({ items: $event })" />
          <button type="button" @click="patch({ items: undefined })">移除元素校验</button></div>
        <button v-else type="button" @click="patch({ items: { type: 'string' } })">设置列表元素类型</button>
      </template>
      <details>
        <summary>其他校验条件</summary>
        <div class="grid two" v-if="bounds.length">
          <label v-for="[key, text] in bounds" :key="key" class="field">{{ text }}<input type="number" :value="schema[key]" :min="key.endsWith('Length') || key.endsWith('Items') ? 0 : undefined" :step="['number', 'integer'].includes(schema.type) ? 'any' : 1" @change="setBound(key, $event)"></label>
        </div>
        <label class="field">字段标题<input :value="schema.title" @input="patch({ title: ($event.target as HTMLInputElement).value || undefined })" maxlength="1024"></label>
        <label class="field">字段说明<input :value="schema.description" @input="patch({ description: ($event.target as HTMLInputElement).value || undefined })" maxlength="1024"></label>
        <StructuredValue v-if="schema.enum" :model-value="schema.enum" label="允许值" optional @update:model-value="patch({ enum: Array.isArray($event) && $event.length ? $event : undefined })" />
        <button v-else type="button" @click="patch({ enum: [schema.type === 'boolean' ? true : ['number', 'integer'].includes(schema.type) ? 0 : schema.type === 'null' ? null : schema.type === 'object' ? {} : schema.type === 'array' ? [] : ''] })">限制为指定值</button>
      </details>
      <button v-if="root" type="button" @click="emit('update:modelValue', undefined)">移除{{ label }}</button>
    </template>
    <small v-if="error" class="error" role="alert">{{ error }}</small>
  </div>
</template>

<style scoped>
.schema-editor { display:grid; gap:8px; justify-items:start; width:100%; min-width:0; }
.schema-field { width:100%; padding:10px; border:1px solid var(--line); border-radius:6px; display:grid; gap:9px; min-width:0; }
.schema-field-head { display:flex; width:100%; align-items:center; gap:8px; }
.schema-field-head > input { flex:1; width:0; min-width:0; }
.schema-field-head label, .schema-field-head button { flex-shrink:0; }
.schema-type { margin:0; min-width:140px; }
.schema-editor > details { width:100%; padding:8px 10px; margin:4px 0; }
.schema-editor .check { padding:0; }
</style>
