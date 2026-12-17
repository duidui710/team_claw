<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { applicable, policies, type Policy } from '../policies';
import { policyPresentation, policyShortcuts, type PolicyMenuItem } from '../policyNavigation';
import { policyRuleFields, requestTransformRuleIssue, validateRuleNumbers } from '../policyRules';
import { cloneConfiguration } from '../configuration';
import { errorMessage } from '../api';
import type { LiveGovernance } from '../routeGovernance';
import { exactUrlUnavailableMessage, exactUrlsNeedSubstring } from '../nativeRequestBlocking';
import { notify } from '../state';
import Modal from './Modal.vue';
import PolicyNavigator from './PolicyNavigator.vue';
import RuleRows from './RuleRows.vue';
import RequestSchema from './RequestSchema.vue';
import StructuredValue from './StructuredValue.vue';

const props = defineProps<{
  modelValue: any;
  protocol: string;
  readonly?: boolean;
  onlyKeys?: string[];
  omitKeys?: string[];
  enabledOverride?: boolean;
  live?: LiveGovernance;
  activePolicy?: any;
  published?: boolean;
  inlineKey?: string;
  pluginDialog?: boolean;
  pluginTitle?: string;
}>();
const emit = defineEmits<{
  'update:modelValue': [value: any];
  navigate: [target: 'applications' | 'base'];
  saved: [];
}>();
const selected = ref<Policy>();
const httpMethods = ['GET', 'HEAD', 'POST', 'PUT', 'PATCH', 'DELETE', 'OPTIONS'];
const fields = ref<Record<string, any>>({});
const enabled = ref(false);
const error = ref('');
const opening = ref(false);
const saving = ref(false);
const loaded = ref<any>();
const writeLive = ref<(value: any) => Promise<void>>();
let selection = 0;
const available = computed(() => policies.filter(policy => applicable(policy, props.protocol) &&
  (!props.onlyKeys || props.onlyKeys.includes(policy.key)) &&
  !props.omitKeys?.includes(policy.key) &&
  (!props.live || props.pluginDialog || props.live.entries[policy.key])));
const formFields = computed(() => selected.value?.fields.filter(field =>
  !(selected.value?.key === 'trafficLimits' && props.protocol !== 'MODEL' && field.key.startsWith('tokens')) &&
  !(selected.value?.key === 'tokenQuota' && field.key === 'enabled') &&
  !(selected.value?.key === 'messageTransform' && field.key === 'maxBodyBytes' && !hasBodyRules.value) &&
  !(selected.value?.key === 'requestBlocking' && field.key === 'bodyContains' && (props.protocol === 'MCP_STREAMABLE_HTTP' || props.protocol === 'MODEL')) &&
  !(selected.value?.key === 'ipAccess' && field.key === 'headerName' && fields.value.sourceType !== 'header') &&
  !(props.live?.entries[selected.value!.key]?.omitFields?.includes(field.key))) || []);
const hasBodyRules = computed(() => ['requestRules', 'responseRules'].some(key => fields.value[key]?.some((rule: any) => rule.target === 'BODY')));
const transformAuthorizationField = computed<string | undefined>(() => {
  const entry = props.live ? loaded.value : props.modelValue;
  return entry?.operation?.jsonField ?? (entry?.aiRouting ? 'model' : undefined);
});
const requestRuleIssues = computed<(string | undefined)[]>(() =>
  enabled.value && selected.value?.key === 'messageTransform'
    ? (fields.value.requestRules ?? []).map((rule: any) => requestTransformRuleIssue(
        rule, transformAuthorizationField.value, !props.live && props.protocol === 'MODEL' && !props.modelValue?.aiRouting,
      ))
    : [],
);
const exactBlockingUnavailable = computed(() => enabled.value && selected.value?.key === 'requestBlocking' &&
  exactUrlsNeedSubstring(String(fields.value.urlEquals ?? ''), String(fields.value.urlContains ?? '')));
const rulesFor = (key: string) => policyRuleFields(selected.value?.key + '.' + key,
  props.live?.entries[selected.value!.key]?.headersAndQueryOnly ? 'MCP_STREAMABLE_HTTP' : props.protocol);
const saveHint = computed(() => props.live ? (props.pluginDialog ? '只保存此插件，配置同步到网关后生效。' : '保存后应用到当前接口。') :
  props.onlyKeys ? '应用到表单后，需保存配置才会生效。' : '接口策略随草稿发布生效。');
const summary = computed(() => props.published ? '正在查看线上版本。调整后的草稿发布后生效。'
  : props.readonly ? '正在查看历史修订。创建草稿后可调整接口策略。' : saveHint.value);
const hasPolicy = (model: any, key: string) => Boolean(model?.[key] && model[key].enabled !== false);
function configured(key: string) {
  if (props.onlyKeys) return props.enabledOverride;
  if (props.live) return props.live.entries[key]?.enabled ?? false;
  const config = props.modelValue[key];
  if (key === 'trafficLimits') return ['requestsPerMinute', 'requestsPerDay', 'tokensPerMinute', 'tokensPerDay']
    .some(field => Boolean(config?.[field]));
  return hasPolicy(props.modelValue, key);
}
function state(key: string) {
  const entry = props.live?.entries[key];
  if (entry) return entry.state;
  if (props.published) return configured(key) ? '已发布' : '未设置';
  const previous = props.activePolicy?.[key] ?? null;
  const current = props.modelValue?.[key] ?? null;
  if (JSON.stringify(current) !== JSON.stringify(previous)) return '待发布';
  return configured(key) ? '已发布' : '未设置';
}
const policyName = (policy: Policy) => policy.key !== 'trafficLimits' ? policy.label
  : props.protocol === 'MODEL' ? '默认请求与 Token 限额' : '默认请求限额';
const menuItems = computed(() => [
  ...available.value.map(policy => ({
    ...policyPresentation[policy.key]!,
    key: policy.key, title: policyName(policy), scope: props.live?.entries[policy.key]?.scope || policy.scope,
    current: configured(policy.key), state: state(policy.key),
  })),
  ...(!props.live ? [{ ...policyShortcuts.applications, current: Object.keys(props.modelValue.trafficLimits?.applicationOverrides || {}).length > 0 }] : []),
  ...(props.protocol === 'MODEL' ? [policyShortcuts.base] : []),
  ...(props.live?.extraRules ?? []),
]);
const ruleAction = (item: PolicyMenuItem) => props.readonly ? '查看' : item.current || item.state === '已停用' ? '编辑' : '配置';

function close() {
  if (saving.value) return;
  selection++;
  selected.value = undefined;
}
onMounted(() => {
  if (props.inlineKey) void open(props.inlineKey);
});
async function open(key: string) {
  if (props.live?.extraRules.some(rule => rule.key === key)) {
    props.live.openExtra(key);
    return;
  }
  const policy = available.value.find(item => item.key === key);
  if (!policy) return;
  selected.value = policy;
  error.value = '';
  fields.value = {};
  writeLive.value = undefined;
  const attempt = ++selection;
  let model = props.modelValue;
  if (props.live) {
    opening.value = true;
    try {
      const result = await props.live.load(key);
      if (attempt !== selection) return;
      model = { ...model, [key]: result.configuration, ...(result.probe ? { probe: result.probe } : {}) };
      enabled.value = result.enabled;
      writeLive.value = result.save;
    } catch (reason) {
      if (attempt === selection) error.value = errorMessage(reason);
      return;
    } finally {
      if (attempt === selection) opening.value = false;
    }
  } else {
    opening.value = false;
    enabled.value = configured(policy.key) ?? false;
  }
  loaded.value = model;
  fields.value = Object.fromEntries(policy.fields.map(field => {
    const value = model[policy.key]?.[field.key];
    if (field.type === 'json') return [field.key, value == null ? (policy.key === 'restMcp' ? [] : undefined) : cloneConfiguration(value)];
    if (field.type === 'list') return [field.key, (value || []).join('\n')];
    if (field.type === 'choices') return [field.key, value ?? field.choices?.map(choice => choice.value)];
    return [field.key, value ?? (field.type === 'bool' ? field.defaultValue ?? false : '')];
  }));
}

function toggle(checked: boolean) {
  enabled.value = checked;
  if (checked && selected.value?.key === 'staticResponse') {
    fields.value.body ??= {};
    if (fields.value.status === '') fields.value.status = loaded.value?.probe?.expectedStatus ?? 200;
  }
}

function changeChoice(key: string, value: string, chosen: boolean) {
  const values = fields.value[key] as string[];
  fields.value[key] = chosen ? [...values, value] : values.filter(item => item !== value);
}
const methods = computed(() => String(fields.value.allowedMethods || '').split(/\r?\n/).map(value => value.trim()).filter(Boolean));
function changeMethod(value: string, chosen: boolean) {
  fields.value.allowedMethods = (chosen ? [...methods.value, value] : methods.value.filter(method => method !== value)).join('\n');
}

async function save() {
  const policy = selected.value;
  if (props.readonly || !policy || saving.value || requestRuleIssues.value.some(Boolean) ||
      props.live && (!writeLive.value || exactBlockingUnavailable.value)) return;
  error.value = '';
  try {
    const next = cloneConfiguration(props.live ? loaded.value : props.modelValue);
    if (!enabled.value) {
      if (policy.key === 'trafficLimits' && Object.keys(next.trafficLimits?.applicationOverrides || {}).length) {
        throw Error('此接口已有使用方单独限额。请先移除这些差异限额，或调整默认阈值。');
      }
      delete next[policy.key];
    }
    else {
      const config = { ...next[policy.key] };
      for (const field of formFields.value) {
        let value = fields.value[field.key];
        if (field.type === 'list') {
          const rows = String(value || '').split(/\r?\n/).map(item => item.trim()).filter(Boolean);
          value = policy.key === 'errorResponse' && field.key === 'statuses' ? rows.map(Number) : rows;
          if (field.key === 'statuses' && value.some((code: number) => !Number.isInteger(code) || code < 400 || code > 599)) throw Error('错误状态码须为 400 至 599 的整数。');
        }
        if (value === '' || value === undefined) { delete config[field.key]; continue; }
        if (field.type === 'number') {
          value = Number(value);
          if (!Number.isSafeInteger(value) || value < (field.min ?? 0) || (field.max !== undefined && value > field.max)) {
            throw Error(field.label + '须为' + (field.max === undefined ? `不小于 ${field.min ?? 0} 的` : ` ${field.min ?? 0} 至 ${field.max} 的`) + '整数。');
          }
        }
        const nested = rulesFor(field.key);
        if (nested && Array.isArray(value)) validateRuleNumbers(value, nested, field.label);
        config[field.key] = value;
      }
      if (policy.key === 'tokenQuota') config.enabled = true;
      if (policy.key === 'ipAccess' && config.sourceType !== 'header') delete config.headerName;
      if (policy.key === 'requestBlocking' && !['urlContains','urlEquals','headerContains','bodyContains'].some(field => config[field]?.length)) {
        throw Error('请至少填写一项屏蔽条件。');
      }
      if (policy.key === 'cors' && config.allowCredentials && config.allowedOrigins?.includes('*')) {
        throw Error('允许携带凭据时，请在来源模式中填写 *。');
      }
      if (policy.key === 'cors' && (!props.live || props.pluginDialog)) config.maxAgeSeconds ??= 86400;
      if (policy.key === 'requestValidation' && !config.bodySchema && !config.headerSchema) throw Error('请至少设置请求正文或请求头的校验字段。');
      if (policy.key === 'mcpMetadata' && !config.methods?.length) throw Error('请至少选择一项观测操作。');
      if (policy.key === 'trafficLimits' && !['requestsPerMinute', 'requestsPerDay', 'tokensPerMinute', 'tokensPerDay'].some(key => config[key])) {
        throw Error('请至少填写一项接口默认限额。');
      }
      if (policy.key === 'responseCache' && !config.ttlSeconds) throw Error('请填写缓存有效期。');
      if (policy.key === 'errorResponse' && (!config.statuses?.length && !config.gatewayErrors?.length || config.statuses?.length > 32)) {
        throw Error('请填写最多 32 个上游状态码，或配置至少一条入口错误规则。');
      }
      if (policy.key === 'trafficTag' && config.weights?.reduce((sum: number, row: any) => sum + row.weight, 0) > 100) {
        throw Error('标签权重合计不能超过 100。');
      }
      if (policy.key === 'pathRewrite' && config.rules?.some((row: any) => row.queryAppend != null && row.queryTemplate != null)) {
        throw Error('每条路径规则只能选择追加查询参数或替换查询参数。');
      }
      if (policy.key === 'messageTransform' && !hasBodyRules.value) delete config.maxBodyBytes;
      if (policy.key === 'staticResponse') {
        if (!config.status || config.status === 204) throw Error('请选择可返回正文的 2xx 状态码。');
        if (next.probe) next.probe.expectedStatus = config.status;
      }
      next[policy.key] = config;
      const bodyTransform = next.messageTransform?.requestRules?.some((rule: any) => rule.target === 'BODY');
      if ((next.dataMasking && next.responseCache) || (bodyTransform && (next.dataMasking || next.responseCache))) {
        throw Error('请求脱敏、响应缓存、请求正文转换不能同时启用。请先关闭冲突的规则。');
      }
      if (next.localRateLimit && Boolean(next.localRateLimit.requestsPerSecond) === Boolean(next.localRateLimit.requestsPerMinute)) throw Error('请填写每秒或每分钟请求数，两者选一。');
      if (next.trafficLimits?.requestsPerMinute && next.trafficLimits?.requestsPerDay || next.trafficLimits?.tokensPerMinute && next.trafficLimits?.tokensPerDay) {
        throw Error('同一类限额请选择分钟或每天，两者选一。');
      }
      if (next.ipAccess && Boolean(next.ipAccess.allowCidrs?.length) === Boolean(next.ipAccess.denyCidrs?.length)) throw Error('请填写允许名单或拒绝名单，两者选一。');
      if (next.staticResponse && (next.messageTransform || next.errorResponse || next.responseCache || next.pathRewrite)) {
        throw Error('启用静态应答前，请关闭转换、错误应答、响应缓存和路径改写。');
      }
      if (next.errorResponse && next.messageTransform?.responseRules?.some((rule: any) => rule.target === 'BODY')) throw Error('错误应答与响应正文转换只能启用一项。');
    }
    if (props.live) {
      saving.value = true;
      await writeLive.value!(next);
      emit('saved');
      if(props.pluginDialog)notify('插件已保存。');
    } else {
      emit('update:modelValue', next);
      if (!props.onlyKeys) notify('策略已应用到草稿。点击“保存草稿”保存本次修改。');
    }
    selected.value = undefined;
  } catch (reason) {
    error.value = errorMessage(reason);
  } finally {
    saving.value = false;
  }
}
defineExpose({ save, open });
</script>

<template>
  <div v-if="!inlineKey && !pluginDialog" class="policy-editor">
    <div v-if="!onlyKeys" class="policy-intro">
      <div>
        <h2>{{live ? '治理规则' : '接口策略'}}</h2>
        <p class="policy-scope"><span>作用于</span><strong>{{ modelValue.key || '新接口' }}</strong><code v-if="modelValue.path">{{ modelValue.path }}</code></p>
        <p class="muted">{{ summary }}</p>
      </div>
      <div v-if="$slots['scope-actions']" class="policy-scope-actions"><slot name="scope-actions" /></div>
    </div>
    <PolicyNavigator v-if="!onlyKeys" :items="menuItems" :current-label="live ? '已启用' : '已配置'" inactive-label="未设置"
      show-applied-first :readonly-actions="readonly">
      <template #action="{item}">
        <button v-if="item.key==='applications' || item.key==='base'" type="button" :aria-label="'打开' + item.title" @click="emit('navigate', item.key)">打开设置</button>
        <button v-else type="button" :aria-label="ruleAction(item) + item.title" @click="open(item.key)">{{ ruleAction(item) }}</button>
      </template>
    </PolicyNavigator>
    <div v-for="policy in onlyKeys ? available : []" :key="policy.key" class="single-policy">
      <strong>{{ policy.label }}</strong>
      <span class="tag" :class="{ ok: configured(policy.key) }">{{ configured(policy.key) ? '已启用' : '未启用' }}</span>
      <button type="button" :aria-label="(readonly ? '查看' : '配置') + policy.label" @click="open(policy.key)">{{ readonly ? '查看' : '配置' }}</button>
    </div>
  </div>
  <component v-if="selected" :is="inlineKey ? 'section' : Modal" :title="inlineKey ? undefined : pluginTitle || policyName(selected)" @close="close">
    <div class="rule-context"><strong>{{ live?.entries[selected.key]?.scope || selected.scope }}</strong><p>{{ selected.note }}</p>
      <p v-if="live?.entries[selected.key]?.headersAndQueryOnly">此接口可编辑请求头、查询参数和响应头。</p>
      <p v-if="selected.key==='responseCache' && protocol==='MODEL'">模型缓存适用于非流式 JSON。请求最多 32 KiB，响应最多 256 KiB。超出上限时照常转发。</p>
      <p v-else-if="selected.key==='responseCache'">HTTP 缓存要求 GET 无请求体、无 Cookie 或条件请求头，并使用未压缩的 JSON 响应。</p>
    </div>
    <p v-if="opening" role="status">正在读取当前规则…</p>
    <fieldset v-else-if="!live || writeLive" :disabled="readonly || saving">
      <label class="enable-rule"><b>启用{{ policyName(selected) }}</b>
        <input type="checkbox" role="switch" :checked="enabled" @change="toggle(($event.target as HTMLInputElement).checked)">
      </label>
      <div v-if="enabled" class="policy-fields">
        <p v-if="exactBlockingUnavailable" class="notice warn field-wide" role="status">
          {{ exactUrlUnavailableMessage }}
          <template v-if="live">请移除精确匹配项或停用这条规则后再保存。</template>
          <template v-else-if="!readonly">可以先保存草稿，等平台支持后再发布。不要添加无关的「URL 包含」条件，以免误拦其他请求。保存草稿不会影响线上配置。</template>
        </p>
        <p v-if="selected.key==='cors' && !String(fields.allowedOrigins||'').trim() && !String(fields.allowedOriginPatterns||'').trim()"
           class="notice warn">请填写允许的网页来源。现有跨域插件留空时可能允许任意来源。</p>
        <div v-for="field in formFields" :key="field.key" :class="['policy-field', { 'field-wide': field.type === 'json' || field.type === 'choices' }]">
          <fieldset v-if="selected.key === 'cors' && field.key === 'allowedMethods'" class="method-field">
            <legend>{{ field.label }}</legend>
            <div class="http-methods">
              <label v-for="method in httpMethods" :key="method">
                <input type="checkbox" :checked="methods.includes(method)" @change="changeMethod(method, ($event.target as HTMLInputElement).checked)">
                {{ method }}
              </label>
            </div>
            <details>
              <summary>手动填写方法</summary>
              <textarea v-model="fields.allowedMethods" aria-label="手动填写允许的方法" rows="2" placeholder="每行一项" />
            </details>
          </fieldset>
          <template v-else-if="rulesFor(field.key)">
            <h3>{{ field.label }}</h3>
            <p v-if="selected.key==='messageTransform' && field.key==='requestRules' && transformAuthorizationField" class="small muted">
              「{{ transformAuthorizationField }}」参与此接口的授权，请在「接口与上游」配置该字段。
            </p>
            <RuleRows v-model="fields[field.key]" :fields="rulesFor(field.key)!" :label="selected.key === 'restMcp' ? '参数' : '规则'"
                      :row-errors="selected.key === 'messageTransform' && field.key === 'requestRules' ? requestRuleIssues : undefined" />
          </template>
          <template v-else-if="selected.key === 'requestValidation' && field.type === 'json'">
            <h3>{{ field.label }}</h3>
            <RequestSchema v-model="fields[field.key]" :label="field.label" root :headers="field.key === 'headerSchema'" />
          </template>
          <template v-else-if="field.type === 'json'">
            <h3>{{ field.label }}</h3>
            <StructuredValue v-model="fields[field.key]" :label="field.label" object-only :optional="selected.key !== 'staticResponse'" />
          </template>
          <fieldset v-else-if="field.type === 'choices'">
            <legend>{{ field.label }}</legend>
            <label v-for="choice in field.choices" :key="choice.value" class="check">
              <input type="checkbox" :checked="fields[field.key].includes(choice.value)" @change="changeChoice(field.key, choice.value, ($event.target as HTMLInputElement).checked)">
              {{ choice.label }}
            </label>
          </fieldset>
          <label v-else class="field">{{ field.label }}
            <textarea v-if="field.type === 'list'" v-model="fields[field.key]" rows="3" placeholder="每行一项" />
            <input v-else-if="field.type === 'bool'" v-model="fields[field.key]" type="checkbox">
            <select v-else-if="field.type === 'select'" v-model="fields[field.key]">
              <option v-for="option in field.choices" :key="option.value" :value="option.value">{{ option.label }}</option>
            </select>
            <input v-else v-model="fields[field.key]" :type="field.type === 'number' ? 'number' : 'text'" :min="field.min" :max="field.max">
            <small v-if="field.help">{{ field.help }}</small>
          </label>
        </div>
      </div>
    </fieldset>
    <p v-if="inlineKey && error" class="error" role="alert">{{ error }}</p>
    <p v-if="inlineKey && !readonly" class="muted small">{{ saving ? '正在应用规则…' : saveHint }}</p>
    <template v-if="!inlineKey" #footer>
      <p v-if="error" class="error rule-error" role="alert">{{ error }}</p>
      <div class="rule-footer">
        <small v-if="!readonly && (!live || writeLive)">{{ saveHint }}</small>
        <div class="rule-footer-actions">
          <button type="button" :disabled="saving" @click="close">{{ readonly ? '关闭' : '取消' }}</button>
          <button v-if="!readonly && (!live || writeLive)" type="button" class="primary" :disabled="saving || requestRuleIssues.some(Boolean) || Boolean(live && exactBlockingUnavailable)" @click="save">
            {{ saving ? '正在保存…' : live ? (pluginDialog ? '保存' : '保存规则') : onlyKeys ? '应用到当前表单' : '应用到草稿' }}
          </button>
        </div>
      </div>
    </template>
  </component>
</template>

<style scoped>
.policy-intro p, .rule-context p { margin:4px 0 0; }
.policy-intro { display:flex; align-items:flex-start; justify-content:space-between; flex-wrap:wrap; gap:12px 18px; padding:15px 16px; margin:16px 0 20px; background:#f7f9fc; border:1px solid var(--line); border-radius:7px; }
.policy-intro h2 { margin:0 0 7px; }
.policy-scope { display:flex; align-items:baseline; flex-wrap:wrap; gap:7px; font-size:13px; overflow-wrap:anywhere; }
.policy-scope > span { color:var(--muted); }
.policy-scope-actions { display:flex; align-items:center; flex-wrap:wrap; gap:8px 12px; }
.single-policy { display:grid; grid-template-columns:minmax(0,1fr) auto auto; gap:12px; align-items:center; padding:11px 0; }
.rule-context { padding:10px 13px; background:#f7f9fc; border-left:3px solid #a4b7df; border-radius:0 5px 5px 0; font-size:13px; }
.rule-context p { color:var(--muted); }
.enable-rule { display:flex; gap:12px; justify-content:space-between; align-items:center; padding:16px 0; }
.enable-rule input { width:19px; height:19px; accent-color:var(--primary); }
.policy-fields { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); align-items:start; gap:14px 18px; border-top:1px solid var(--line); padding-top:14px; }
.policy-field { min-width:0; }
.policy-field > label { margin:0; }
.policy-fields > .notice, .policy-field.field-wide { grid-column:1/-1; }
.policy-field :deep(textarea) { min-height:60px; }
.method-field { margin:0; padding:0; min-width:0; border:0; }
.method-field legend { margin-bottom:5px; }
.http-methods { display:flex; flex-wrap:wrap; gap:5px; }
.http-methods label { display:flex; align-items:center; gap:4px; padding:4px 6px; border:1px solid var(--line); border-radius:4px; font-size:12px; }
.http-methods label:has(input:checked) { border-color:#a4b7df; background:var(--primary-wash); }
.http-methods input { margin:0; accent-color:var(--primary); }
.method-field details { margin-top:6px; font-size:12px; }
.rule-footer { display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:8px 16px; }
.rule-footer small { color:var(--muted); }
.rule-footer-actions { display:flex; flex-wrap:wrap; gap:8px; margin-left:auto; }
.rule-error { margin:0 0 10px; }
@media(max-width:570px) {
  .policy-fields { grid-template-columns:minmax(0,1fr); }
  .policy-intro { padding:12px; }
}
</style>
