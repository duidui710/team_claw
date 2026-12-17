<script setup lang="ts">
import { computed } from 'vue';
import { configurationField, lineValues, setConfigurationField } from './configurationFields';
import RuleRows from './RuleRows.vue';
import StructuredValue from './StructuredValue.vue';
import type { RuleField } from '../policyRules';

const props = defineProps<{ modelValue: Record<string, any>; providers?: {name: string}[] }>();
const emit = defineEmits<{ 'update:modelValue': [value: Record<string, any>] }>();
const has = (key: string) => Object.hasOwn(props.modelValue, key);
const get = (key: string, fallback?: any) => configurationField(props.modelValue, key, fallback);
const set = (key: string, value: unknown) => emit('update:modelValue', setConfigurationField(props.modelValue, key, value));
const text = (event: Event) => (event.target as HTMLInputElement).value;
const checked = (event: Event) => (event.target as HTMLInputElement).checked;
const rows = (key: string) => get(key, []) as string[];
function setNumber(key: string, event: Event) {
  const input = event.target as HTMLInputElement;
  if (input.validity.valid) set(key, input.value === '' ? null : input.valueAsNumber);
}
const matchGroups = computed(() => [
  { key: has('headerPredicates') ? 'headerPredicates' : 'headers', label: '请求头匹配' },
  { key: has('urlParamPredicates') ? 'urlParamPredicates' : 'urlParams', label: '查询参数匹配' },
].filter(group => has(group.key)));
const matchFields: RuleField[] = [
  {key:'key',label:'字段名称'},
  {key:'matchType',label:'匹配方式',type:'select',options:['EQUAL','PRE','REGULAR'],default:'EQUAL'},
  {key:'matchValue',label:'匹配值'},
  {key:'caseSensitive',label:'区分大小写',type:'bool',default:true},
];
const headerFields: RuleField[] = [{ key:'key', label:'头名称' }, { key:'value', label:'头的内容' }];
const sides = [{key:'request',label:'请求'},{key:'response',label:'响应'}];
const headerActions = [{key:'add',label:'追加'},{key:'set',label:'覆盖'}];
const corsFields = [
  {key:'allowOrigins',label:'允许的网页来源'},{key:'allowMethods',label:'允许的方法'},
  {key:'allowHeaders',label:'允许的请求头'},{key:'exposeHeaders',label:'浏览器可读响应头'},
];
const additional = [
  {key:'timeout',label:'入口超时'},{key:'redirect',label:'入口重定向'},
  {key:'mock',label:'入口模拟应答'},{key:'rateLimit',label:'入口限流'},
  {key:'customConfigs',label:'自定义入口参数'},{key:'customLabels',label:'自定义标签'},
];
const hasMasked = (value: unknown): boolean => value === '[已隐藏凭据]' ||
  (!!value && typeof value === 'object' && Object.values(value).some(hasMasked));
const fallbackTargets = computed<any[]>(() => get('fallbackConfig.upstreams', []));
function changeFallback(index: number, value: Record<string, unknown>) {
  set('fallbackConfig.upstreams', fallbackTargets.value.map((row, i) => i === index ? {...row,...value} : row));
}
function addFallback() {
  const provider = props.providers?.find(item => !fallbackTargets.value.some(row => row.provider === item.name));
  if (provider) set('fallbackConfig.upstreams', [...fallbackTargets.value, {provider:provider.name,weight:1,modelMapping:{}}]);
}
</script>

<template>
  <details v-if="matchGroups.length">
    <summary>请求匹配条件</summary>
    <p class="small muted">只有满足配置条件的请求才匹配此接口。</p>
    <section v-for="group in matchGroups" :key="group.key" class="route-policy-group">
      <h4>{{ group.label }}</h4>
      <fieldset :disabled="hasMasked(get(group.key))">
        <RuleRows :model-value="get(group.key)" :fields="matchFields" label="条件" @update:model-value="set(group.key,$event)" />
      </fieldset>
    </section>
  </details>
  <details v-if="has('headerControl')">
    <summary>请求头与响应头处理</summary>
    <label class="check"><input type="checkbox" :checked="get('headerControl.enabled',false)" @change="set('headerControl.enabled',checked($event))"> 启用请求头与响应头处理</label>
    <div v-if="get('headerControl.enabled',false)">
      <section v-for="side in sides" :key="side.key" class="route-policy-group">
        <h4>{{ side.label }}头</h4>
        <fieldset v-for="op in headerActions" :key="op.key" :disabled="hasMasked(get('headerControl.'+side.key+'.'+op.key))">
          <RuleRows :model-value="get('headerControl.'+side.key+'.'+op.key)" :fields="headerFields" :label="op.label+side.label+'头'" @update:model-value="set('headerControl.'+side.key+'.'+op.key,$event)" />
        </fieldset>
        <label class="field">移除{{ side.label }}头
          <textarea rows="2" placeholder="每行一个头名称" :value="rows('headerControl.'+side.key+'.remove').join('\n')"
                    :disabled="hasMasked(get('headerControl.'+side.key+'.remove'))"
                    @change="set('headerControl.'+side.key+'.remove',lineValues(text($event)))"></textarea>
        </label>
      </section>
    </div>
  </details>
  <details v-if="has('cors')">
    <summary>入口跨域响应头</summary>
    <label class="check"><input type="checkbox" :checked="get('cors.enabled',false)" @change="set('cors.enabled',checked($event))"> 启用入口跨域响应头</label>
    <div v-if="get('cors.enabled',false)">
      <label v-for="field in corsFields" :key="field.key" class="field">{{ field.label }}
        <textarea rows="2" placeholder="每行一项" :value="rows('cors.'+field.key).join('\n')" @change="set('cors.'+field.key,lineValues(text($event)))"></textarea>
      </label>
      <label class="check"><input type="checkbox" :checked="get('cors.allowCredentials',false)" @change="set('cors.allowCredentials',checked($event))"> 允许携带 Cookie</label>
      <label class="field">预检缓存（秒）<input type="number" min="0" :value="get('cors.maxAge')" @change="setNumber('cors.maxAge',$event)"></label>
    </div>
  </details>
  <details v-if="has('proxyNextUpstream')">
    <summary>上游失败后的重试</summary>
    <label class="check"><input type="checkbox" :checked="get('proxyNextUpstream.enabled',false)" @change="set('proxyNextUpstream.enabled',checked($event))"> 允许重试同一个请求</label>
    <div v-if="get('proxyNextUpstream.enabled',false)">
      <label class="field">尝试次数<input type="number" min="0" :value="get('proxyNextUpstream.attempts')" @change="setNumber('proxyNextUpstream.attempts',$event)"></label>
      <label class="field">重试时限（秒）<input type="number" min="0" :value="get('proxyNextUpstream.timeout')" @change="setNumber('proxyNextUpstream.timeout',$event)"></label>
      <label class="field">重试条件<textarea rows="2" :value="rows('proxyNextUpstream.conditions').join('\n')" @change="set('proxyNextUpstream.conditions',lineValues(text($event)))"></textarea></label>
    </div>
  </details>
  <details v-if="has('fallbackConfig')">
    <summary>备用模型</summary>
    <label class="check"><input type="checkbox" :checked="get('fallbackConfig.enabled',false)" @change="set('fallbackConfig.enabled',checked($event))"> 使用备用模型</label>
    <div v-if="get('fallbackConfig.enabled',false)">
      <label class="field">触发切换的状态码<textarea rows="2" placeholder="每行一个状态码" :value="rows('fallbackConfig.responseCodes').join('\n')" @change="set('fallbackConfig.responseCodes',lineValues(text($event)))"></textarea></label>
      <label class="field">备用选择方式
        <select :value="get('fallbackConfig.fallbackStrategy','RAND')" @change="set('fallbackConfig.fallbackStrategy',text($event))">
          <option value="RAND">随机选择</option>
          <option value="SEQ">按顺序选择</option>
          <option v-if="!['RAND','SEQ'].includes(get('fallbackConfig.fallbackStrategy','RAND'))" :value="get('fallbackConfig.fallbackStrategy')">当前方式 {{ get('fallbackConfig.fallbackStrategy') }}</option>
        </select>
      </label>
      <section v-for="(target,index) in fallbackTargets" :key="index" class="route-policy-group">
        <label class="field">备用提供者
          <select :value="target.provider" @change="changeFallback(index,{provider:text($event)})">
            <option v-if="!providers?.some(p=>p.name===target.provider)" :value="target.provider">{{target.provider}}</option>
            <option v-for="p in providers" :key="p.name" :value="p.name">{{p.name}}</option>
          </select>
        </label>
        <StructuredValue object-only label="备用模型名称映射" :model-value="target.modelMapping||{}" @update:model-value="changeFallback(index,{modelMapping:$event})" />
        <button type="button" @click="set('fallbackConfig.upstreams',fallbackTargets.filter((_,i)=>i!==index))">移除此备用模型</button>
      </section>
      <button type="button" :disabled="!providers?.some(p=>!fallbackTargets.some(row=>row.provider===p.name))" @click="addFallback">添加备用模型</button>
    </div>
  </details>
  <details v-if="additional.some(field => has(field.key))">
    <summary>扩展入口参数</summary>
    <div v-for="field in additional.filter(item=>has(item.key))" :key="field.key" class="route-policy-group">
      <h4>{{ field.label }}</h4>
      <StructuredValue :object-only="field.key.startsWith('custom')" :label="field.label" :model-value="get(field.key,field.key.startsWith('custom')?{}:null)" @update:model-value="set(field.key,$event)" />
    </div>
  </details>
</template>

<style scoped>
details { margin:16px 0; }
summary { cursor:pointer; font-weight:600; }
fieldset { padding:0; border:0; margin:10px 0; min-width:0; }
.route-policy-group { padding:8px 0; }
.route-policy-group h4 { margin:6px 0; }
</style>
