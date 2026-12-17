<script setup lang="ts">
import { computed, ref } from 'vue';
import StructuredValue from './StructuredValue.vue';
import PluginSchemaField from './PluginSchemaField.vue';
import { fieldType,missingRequired,record,resolveSchema,type FormSchema } from '../plugin-form';
import { inputToNativeValue, nativeAccessForms, nativeAccessKind, usesNativeRuleField, validateNativeAccessRule } from '../nativeAccessRules';

const props = defineProps<{ name: string; modelValue: Record<string, any>; enabled?: boolean; schema?: FormSchema; formReadError?: string; requireForm?: boolean; scope?: string }>();
const emit = defineEmits<{ 'update:modelValue': [value: Record<string, unknown>] }>();
const value = computed(() => props.modelValue);
const logSides = [
  { key: 'request', label: '请求' },
  { key: 'response', label: '响应' },
];
const set = (key: string, current: unknown) => emit('update:modelValue', { ...value.value, [key]: current });
const object = (item: unknown): Record<string, any> => item && typeof item === 'object' && !Array.isArray(item) ? item as Record<string, any> : {};

function logValue(side: string, section: string) {
  return object(object(value.value[side])[section]);
}

function setLog(side: string, section: string, key: string, current: unknown) {
  const existing = object(value.value[side]);
  set(side, { ...existing, [section]: { ...logValue(side, section), [key]: current } });
}

function setLogSize(side: string, event: Event) {
  const input = event.target as HTMLInputElement;
  if (input.validity.valid && Number.isSafeInteger(input.valueAsNumber)) setLog(side, 'body', 'maxSize', input.valueAsNumber);
}

const knownFields: Record<string, string[]> = {
  'ai-statistics': ['use_default_response_attributes'],
  'geo-ip': ['ip_source_type', 'ip_protocol', 'ip_header_name'],
  'log-request-response': ['request', 'response'],
};
const formKind = computed(() => nativeAccessKind(props.name));
const enteredLines = ref<Record<string, string>>({});
const formFields = computed(() => {
  const kind = formKind.value;
  if (!kind) return [];
  const fields = nativeAccessForms[kind];
  return fields.filter(field => usesNativeRuleField(field, value.value[field.key])
    && (!field.dependsOn || value.value[field.dependsOn[0]] === field.dependsOn[1]));
});
const otherFields = computed(() => {
  const kind = formKind.value;
  const keys = kind ? nativeAccessForms[kind].filter(field => usesNativeRuleField(field, value.value[field.key]))
    .map(field => field.key) : knownFields[props.name];
  return Object.entries(value.value).filter(([key]) => !keys?.includes(key));
});
const hasExplicitFields = computed(() => Boolean(formKind.value || knownFields[props.name]) && !(props.requireForm && props.schema && props.name === 'log-request-response'));
const globalOnlyFields=computed(()=>{
  if(!['ROUTE','DOMAIN'].includes(props.scope||'')||!props.schema)return [];
  return Object.entries(resolveSchema(props.schema,props.schema).properties||{}).filter(([,field])=>resolveSchema(field,props.schema!)['x-scope']==='GLOBAL').map(([key])=>key);
});
const scopedSchema=computed<FormSchema|undefined>(()=>{
  const root=props.schema;
  if(!root||!globalOnlyFields.value.length)return root;
  const merged=resolveSchema(root,root), fields={...merged.properties};
  for(const key of globalOnlyFields.value)fields[key]={...fields[key],readOnly:true};
  return {...merged,properties:fields,required:merged.required?.filter(key=>!globalOnlyFields.value.includes(key))};
});
const usableSchema=computed(()=>{
  const form=scopedSchema.value;
  if(!form)return;
  const resolved=resolveSchema(form,form);
  if((fieldType(resolved)==='object'&&(Object.keys(resolved.properties||{}).length||resolved.additionalProperties||Object.keys(resolved.patternProperties||{}).length))||resolved.oneOf?.length||resolved.anyOf?.length)return form;
});
const advancedSchema=computed<FormSchema|undefined>(()=>{
  if(!usableSchema.value||!hasExplicitFields.value)return;
  const root=resolveSchema(usableSchema.value,usableSchema.value);
  const keys=new Set(formKind.value?nativeAccessForms[formKind.value].map(field=>field.key):knownFields[props.name]);
  const fields=Object.fromEntries(Object.entries(root.properties||{}).filter(([key])=>!keys.has(key)));
  if(!Object.keys(fields).length)return;
  return {...root,oneOf:undefined,anyOf:undefined,properties:fields,required:(root.required||[]).filter(key=>!keys.has(key))};
});
const advancedValues=computed(()=>Object.fromEntries(Object.entries(value.value).filter(([key])=>Object.hasOwn(advancedSchema.value?.properties||{},key))));
function updateAdvanced(current:unknown){
  const next=Object.fromEntries(Object.entries(value.value).filter(([key])=>!Object.hasOwn(advancedSchema.value?.properties||{},key)));
  emit('update:modelValue',{...next,...record(current)});
}

const hasMaskedValue = (value: unknown): boolean => value === '[已隐藏凭据]' ||
  (Array.isArray(value) && value.some(hasMaskedValue));
const sourceIsEmpty = computed(() => !value.value.allow_origins?.length && !value.value.allow_origin_patterns?.length);
function changeRuleField(field: typeof formFields.value[number], event: Event) {
  if (!formKind.value) return;
  const next = { ...value.value };
  const input = (event.target as HTMLInputElement).value;
  if (field.type === 'lines') enteredLines.value[field.key] = input;
  const rendered = inputToNativeValue(formKind.value, field, input);
  if (rendered === undefined) delete next[field.key];
  else next[field.key] = rendered;
  emit('update:modelValue', next);
}
function validate() {
  if(props.requireForm&&!usableSchema.value&&!hasExplicitFields.value)throw new Error('此插件缺少可用的市场表单，未提交配置。');
  if(props.requireForm&&props.enabled&&usableSchema.value&&!hasExplicitFields.value){
    const missing=missingRequired(usableSchema.value,value.value);
    if(missing)throw new Error('请检查「'+missing+'」是否已正确填写。');
  }
  validateNativeAccessRule(props.name, props.enabled === true, value.value);
}
defineExpose({ validate });
</script>

<template>
  <p v-if="globalOnlyFields.length" class="small muted">标注为「原生全局参数」的项目只在全局编辑，当前范围不会改动这些值。</p>
  <PluginSchemaField v-if="usableSchema&&!hasExplicitFields" top label="插件配置" :schema="usableSchema" :root="usableSchema" :model-value="value" :validate-active="enabled" @update:model-value="emit('update:modelValue',record($event))" />
  <div v-else-if="formKind" class="access-rule-fields">
    <p v-if="formKind === 'ip-restriction'" class="small muted">启用后，在允许名单或拒绝名单中选择一项。支持 IPv4、IPv6 和网段。</p>
    <label v-for="field in formFields" :key="field.key" class="field">
      <span>{{ field.label }}<span v-if="field.type === 'lines'">（每行一条）</span></span>
      <select v-if="field.values" :aria-label="field.label" :value="value[field.key] === undefined || value[field.key] === null ? '' : String(value[field.key])"
        :disabled="hasMaskedValue(value[field.key])" @change="changeRuleField(field, $event)">
        <option v-for="[code, text] in field.values" :key="code" :value="code">{{ text }}</option>
      </select>
      <textarea v-else-if="field.type === 'lines'" :aria-label="field.label" rows="3" :placeholder="field.placeholder"
        :value="enteredLines[field.key] ?? (Array.isArray(value[field.key]) ? value[field.key].join('\n') : '')"
        :disabled="hasMaskedValue(value[field.key])" @input="changeRuleField(field, $event)" />
      <input v-else :aria-label="field.label" :type="field.type === 'integer' ? 'number' : 'text'"
        :min="field.min" :max="field.max" :placeholder="field.placeholder" :value="value[field.key] ?? ''"
        :disabled="hasMaskedValue(value[field.key])" @input="changeRuleField(field, $event)">
      <small v-if="field.help">{{ field.help }}</small>
    </label>
    <p v-if="formKind === 'cors' && enabled && sourceIsEmpty" class="notice warn">来源留空会使用允许任意网站的默认规则。</p>
  </div>
  <div v-else-if="name === 'ai-statistics'">
    <h3>模型用量统计</h3>
    <label class="check">
      <input type="checkbox" role="switch" :checked="value.use_default_response_attributes ?? true"
             @change="set('use_default_response_attributes', ($event.target as HTMLInputElement).checked)">
      从标准模型响应中提取用量
    </label>
  </div>
  <div v-else-if="name === 'geo-ip'">
    <h3>客户端 IP 识别</h3>
    <label class="field">IP 地址来源
      <select :value="value.ip_source_type || 'origin-source'" @change="set('ip_source_type', ($event.target as HTMLSelectElement).value)">
        <option value="origin-source">直接连接地址</option>
        <option value="header">可信代理传入的请求头</option>
      </select>
    </label>
    <label v-if="value.ip_source_type === 'header'" class="field">IP 请求头
      <input :value="value.ip_header_name || 'x-forwarded-for'" required @input="set('ip_header_name', ($event.target as HTMLInputElement).value)">
    </label>
    <label class="field">IP 版本
      <select :value="value.ip_protocol || 'ipv4'" @change="set('ip_protocol', ($event.target as HTMLSelectElement).value)">
        <option value="ipv4">IPv4</option>
        <option v-if="value.ip_protocol === 'ipv6'" value="ipv6">IPv6（已有配置）</option>
        <option v-if="value.ip_protocol && !['ipv4','ipv6'].includes(value.ip_protocol)" :value="value.ip_protocol">{{ value.ip_protocol }}（已有配置）</option>
      </select>
    </label>
  </div>
  <div v-else-if="name === 'log-request-response'" class="native-log-fields">
    <h3>网关调试日志</h3>
    <p class="small muted">这些选项控制网关访问日志中的片段。业务调用原文在「调用记录」查询。</p>
    <fieldset v-for="side in logSides" :key="side.key">
      <legend>{{ side.label }}</legend>
      <label class="check">
        <input type="checkbox" :checked="logValue(side.key, 'headers').enabled === true"
               @change="setLog(side.key, 'headers', 'enabled', ($event.target as HTMLInputElement).checked)">
        记录{{ side.label }}头
      </label>
      <label class="check">
        <input type="checkbox" :checked="logValue(side.key, 'body').enabled === true"
               @change="setLog(side.key, 'body', 'enabled', ($event.target as HTMLInputElement).checked)">
        记录{{ side.label }}正文
      </label>
      <label class="field">{{ side.label }}正文大小上限（字节）
        <input required type="number" min="1" step="1" :value="logValue(side.key, 'body').maxSize ?? 10240"
               @change="setLogSize(side.key, $event)">
      </label>
      <label class="field">{{ side.label }}正文类型
        <textarea rows="2" placeholder="每行一种，例如 application/json"
                  :value="(logValue(side.key, 'body').contentTypes || []).join('\n')"
                  @change="setLog(side.key, 'body', 'contentTypes', ($event.target as HTMLTextAreaElement).value.split(/\r?\n/).map(x => x.trim()).filter(Boolean))"></textarea>
      </label>
    </fieldset>
  </div>
  <details v-if="advancedSchema&&usableSchema">
    <summary>高级参数</summary>
    <PluginSchemaField top label="高级参数" :schema="advancedSchema" :root="usableSchema" :model-value="advancedValues" :validate-active="enabled" @update:model-value="updateAdvanced" />
  </details>
  <details v-if="hasExplicitFields && otherFields.some(([key])=>!Object.hasOwn(advancedSchema?.properties||{},key))">
    <summary>其他已保存参数</summary>
    <div v-for="[key, current] in otherFields.filter(([key])=>!Object.hasOwn(advancedSchema?.properties||{},key))" :key="key" class="saved-rule-field">
      <StructuredValue :label="key" :model-value="current" @update:model-value="set(key, $event)" />
    </div>
  </details>
  <p v-if="requireForm&&!hasExplicitFields&&!usableSchema" class="notice warn" role="status">{{formReadError || '这个插件暂缺可用的字段说明，尚不能在市场配置。'}}</p>
  <StructuredValue v-else-if="!requireForm&&!hasExplicitFields&&!usableSchema" object-only label="插件参数" :model-value="value"
    @update:model-value="emit('update:modelValue', $event as Record<string, unknown>)" />
</template>

<style scoped>
.native-log-fields fieldset { padding:12px; margin:12px 0; border:1px solid var(--line); border-radius:6px; }
.native-log-fields .check { margin:6px 0; }
.saved-rule-field { padding:8px 0; }
</style>
