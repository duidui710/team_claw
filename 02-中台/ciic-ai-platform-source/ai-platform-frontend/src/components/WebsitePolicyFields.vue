<script setup lang="ts">
import { computed } from 'vue';
import type { RuleField } from '../policyRules';
import RuleRows from './RuleRows.vue';

const props = defineProps<{ plugin: string; modelValue: Record<string, any> }>();
const emit = defineEmits<{ 'update:modelValue': [value: Record<string, any>] }>();
function set(key: string, value: unknown) {
  emit('update:modelValue', { ...props.modelValue, [key]: value === '' ? undefined : value });
}
function lines(value: string) { return value.split(/\r?\n/).map(line => line.trim()).filter(Boolean); }
const matchFields: RuleField[] = [
  { key: 'name', label: '规则名称', type: 'text' },
  { key: 'grayKeyValue', label: '允许进入灰度的用户标识', type: 'list', default: [] },
  { key: 'grayTagKey', label: '用于匹配的标签名', type: 'text', omitWhenBlank: true },
  { key: 'grayTagValue', label: '可匹配的标签值', type: 'list', default: [] },
];
const deployments: RuleField[] = [
  { key: 'name', label: '对应规则名称', type: 'text' },
  { key: 'version', label: '网页版本', type: 'text' },
  { key: 'backendVersion', label: '关联服务版本', type: 'text', omitWhenBlank: true },
  { key: 'enabled', label: '启用该灰度版本', type: 'bool', default: true },
];
const rewriteFields: RuleField[] = [
  { key: 'path', label: '匹配路径前缀', type: 'text' },
  { key: 'destination', label: '目标文件路径', type: 'text' },
];
const rewrite = computed(() => props.modelValue.rewrite || {});
function setRewrite(key: string, value: unknown) {
  set('rewrite', { ...rewrite.value, [key]: value === '' ? undefined : value });
}
function rewriteRows(key: string) {
  return Object.entries(rewrite.value[key] || {}).map(([path, destination]) => ({ path, destination }));
}
function setRewriteRows(key: string, rows: {path: string; destination: string}[]) {
  setRewrite(key, Object.fromEntries(rows.map(row => [row.path, row.destination])));
}
function validate() {
  const v = props.modelValue;
  if (props.plugin === 'cache-control' && (!v.suffix?.trim() || !v.expires?.trim())) {
    throw new Error('请填写资源后缀和缓存期限。');
  }
  if (props.plugin === 'frontend-gray') {
    const names = new Set<string>(v.rules?.map((rule: any) => String(rule.name ?? '').trim()));
    if (!v.baseDeployment?.version || !names.size || names.has('') ||
        names.size !== v.rules.length || !v.grayDeployments?.length ||
        v.grayDeployments.some((deployment: any) => !deployment.version || !names.has(deployment.name))) {
      throw new Error('请填写基准版本，给每条规则命名，并将灰度版本关联到已填写的规则。');
    }
    for (const key of ['indexRouting','fileRouting']) {
      if (rewriteRows(key).some(row => !row.path.startsWith('/') || typeof row.destination !== 'string' || !row.destination.startsWith('/'))) {
        throw new Error('路径映射的入口和目标文件都须以 / 开头。');
      }
    }
  }
  if (props.plugin === 'bot-detect' && (!v.deny?.length && !v.allow?.length ||
      v.blocked_code !== undefined && (!Number.isInteger(v.blocked_code) || v.blocked_code < 400 || v.blocked_code > 599))) {
    throw new Error('请填写允许或拒绝条件。拦截状态码须为 400 至 599。');
  }
}
defineExpose({ validate });
</script>

<template>
  <template v-if="plugin==='cache-control'">
    <label class="field">资源后缀<input :value="modelValue.suffix ?? ''" @input="set('suffix',($event.target as HTMLInputElement).value.trim())">
      <small>例如 css。仅匹配该文件后缀的资源设置缓存。</small>
    </label>
    <label class="field">缓存期限<input :value="modelValue.expires ?? ''" @input="set('expires',($event.target as HTMLInputElement).value.trim())">
      <small>例如 600 秒可填写 600。</small>
    </label>
  </template>
  <template v-else-if="plugin==='frontend-gray'">
    <label class="field">基准网页版本<input :value="modelValue.baseDeployment?.version ?? ''"
      @input="set('baseDeployment',{ ...modelValue.baseDeployment,version:($event.target as HTMLInputElement).value.trim() })"></label>
    <label class="field">用户标识名称<input :value="modelValue.grayKey ?? ''" @input="set('grayKey',($event.target as HTMLInputElement).value.trim())">
      <small>例如 userid，从页面请求头或 Cookie 读取。</small>
    </label>
    <label class="field">用户标识中的子字段<input :value="modelValue.graySubKey ?? ''" @input="set('graySubKey',($event.target as HTMLInputElement).value.trim())"></label>
    <h3>灰度用户条件</h3>
    <RuleRows :model-value="modelValue.rules" :fields="matchFields" label="匹配条件" @update:model-value="set('rules',$event)" />
    <h3>灰度版本</h3>
    <RuleRows :model-value="modelValue.grayDeployments" :fields="deployments" label="版本" @update:model-value="set('grayDeployments',$event)" />
    <details>
      <summary>网页和静态文件路径</summary>
      <label class="field">目标主机<input :value="rewrite.host ?? ''" @input="setRewrite('host',($event.target as HTMLInputElement).value.trim())"></label>
      <label class="field">页面不存在时的目标路径<input :value="rewrite.notFoundUri ?? ''" @input="setRewrite('notFoundUri',($event.target as HTMLInputElement).value.trim())"></label>
      <p class="small muted">在目标文件路径中用 {version} 引用网页版本。</p>
      <h3>首页路径</h3>
      <RuleRows :model-value="rewriteRows('indexRouting')" :fields="rewriteFields" label="首页映射" @update:model-value="setRewriteRows('indexRouting',$event)" />
      <h3>资源路径</h3>
      <RuleRows :model-value="rewriteRows('fileRouting')" :fields="rewriteFields" label="资源映射" @update:model-value="setRewriteRows('fileRouting',$event)" />
    </details>
  </template>
  <template v-else>
    <label class="field">允许的客户端标识表达式<textarea :value="(modelValue.allow ?? []).join('\n')" rows="3"
      @change="set('allow',lines(($event.target as HTMLTextAreaElement).value))"></textarea></label>
    <label class="field">拒绝的客户端标识表达式<textarea :value="(modelValue.deny ?? []).join('\n')" rows="3"
      @change="set('deny',lines(($event.target as HTMLTextAreaElement).value))"></textarea></label>
    <label class="field">拦截状态码<input :value="modelValue.blocked_code ?? ''" type="number" min="400" max="599" placeholder="403"
      @input="set('blocked_code',($event.target as HTMLInputElement).value ? ($event.target as HTMLInputElement).valueAsNumber : '')"></label>
    <label class="field">拦截提示<input :value="modelValue.blocked_message ?? ''" @input="set('blocked_message',($event.target as HTMLInputElement).value)"></label>
  </template>
</template>
