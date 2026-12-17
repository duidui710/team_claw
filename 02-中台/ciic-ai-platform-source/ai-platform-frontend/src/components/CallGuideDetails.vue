<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue';
import { notify } from '../state';
import { parameterValue, requestExample, type CallParameter, type PublishedCallGuide } from '../published-call-guide';
import { configureExample, editableExampleField, fieldChoices, initialExampleValue, parameterKey } from '../request-example-fields';

const props = defineProps<{ guide: PublishedCallGuide; url?: string; accessMode?: string; protocol?: string }>();
const edits = ref<Record<string, string>>({});
const instance = useId();
watch(() => [props.url, props.guide.model], ([url, model], [oldUrl, oldModel]) => {
  if (url !== oldUrl || model !== oldModel) edits.value = {};
});
const applicationKey = computed(() => props.accessMode === 'APPLICATION_KEY');
const configured = computed(() => props.url ? configureExample(props.guide, edits.value) : { guide: props.guide, errors: {} });
const command = computed(() => requestExample(configured.value.guide, props.url || '', applicationKey.value, props.protocol));
const invalid = computed(() => Object.keys(configured.value.errors).length > 0);
const canConfigure = computed(() => !!command.value && props.guide.parameters.some(editable));
const positions: Record<string, string> = { BODY: '请求体', HEADER: '请求头', QUERY: '查询参数', EVENT: '消息事件' };
const limits: Record<string, string> = {
  minimum: '最小值', maximum: '最大值', minLength: '最短', maxLength: '最长', minItems: '最少项数', maxItems: '最多项数',
};
const thinkingNotes = computed(() => {
  if (props.protocol !== 'MODEL') return [];
  const result: string[] = [];
  const settings = props.guide.chatThinking;
  const body = props.guide.parameters.filter(field => field.location === 'BODY');
  if (settings?.toggleField === 'UNAVAILABLE') result.push('思考开关不可切换');
  else if (!settings?.toggleField && !body.some(field => field.name === 'enable_thinking')) result.push('思考开关未声明');
  if (settings?.effortValues?.length === 0) result.push('思考强度不可调');
  else if (!body.some(field => field.name === 'reasoning_effort')) result.push('思考强度未声明');
  return result;
});

function editable(field: CallParameter) {
  return !!props.url && editableExampleField(props.guide, field);
}
function included(field: CallParameter) {
  return field.required || Object.hasOwn(edits.value, parameterKey(field));
}
function editValue(field: CallParameter) {
  return edits.value[parameterKey(field)] ?? initialExampleValue(props.guide, field);
}
function toggle(field: CallParameter, event: Event) {
  const key = parameterKey(field);
  const next = { ...edits.value };
  if ((event.target as HTMLInputElement).checked) next[key] = initialExampleValue(props.guide, field);
  else delete next[key];
  edits.value = next;
}
function update(field: CallParameter, event: Event) {
  edits.value = { ...edits.value, [parameterKey(field)]: (event.target as HTMLInputElement).value };
}
function choiceTitle(field: CallParameter, value: unknown) {
  if (typeof value === 'boolean' && (field.name === 'stream' || field.name.endsWith('enable_thinking'))) {
    return value ? '开启' : '关闭';
  }
  return parameterValue(value);
}
function constraints(field: CallParameter) {
  return Object.entries(field.constraints).map(([name, value]) =>
    name === 'enum' && Array.isArray(value) ? value.map(choice => choiceTitle(field, choice)).join('、')
      : limits[name] + ' ' + parameterValue(value)).join('，');
}
function fieldError(field: CallParameter) {
  return configured.value.errors[parameterKey(field)];
}
function errorId(index: number) {
  return instance + '-parameter-' + index;
}
async function copy() {
  if (invalid.value) return;
  try {
    await navigator.clipboard.writeText(command.value);
    notify('已复制请求示例');
  } catch {
    notify('可选中示例并手动复制。');
  }
}
</script>

<template>
  <details class="call-guide">
    <summary>{{ url ? '调用示例与参数' : '请求参数说明' }}</summary>
    <section v-if="guide.parameters.length" class="guide-section" aria-label="请求参数">
      <div class="guide-head">
        <h4>请求参数</h4>
        <a v-if="url && protocol==='MODEL'" href="https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create"
          target="_blank" rel="noopener noreferrer">Chat Completions 协议参考</a>
      </div>
      <p v-if="thinkingNotes.length">{{ thinkingNotes.join('，') }}。</p>
      <div class="parameter-table">
        <table>
          <thead><tr><th scope="col">参数</th><th scope="col">填写要求</th><th scope="col">默认值</th>
            <th scope="col">{{ canConfigure ? '示例设置' : '取值' }}</th></tr></thead>
          <tbody>
            <tr v-for="(field, index) in guide.parameters" :key="parameterKey(field)">
              <th scope="row"><code>{{ field.name }}</code><small>{{ field.label }} · {{ guide.transport==='MULTIPART' && field.location==='BODY' ? '表单' : positions[field.location] }} · {{ field.type }}</small></th>
              <td>{{ field.required ? '必填' : '选填' }}</td>
              <td>
                <code v-if="field.defaultValue!==undefined">{{ choiceTitle(field, field.defaultValue) }}</code>
                <span v-else>{{ field.required || field.fixed ? '—' : '未声明' }}</span>
                <small v-if="!url && field.trialDefault!==undefined">试用 {{ choiceTitle(field, field.trialDefault) }}</small>
              </td>
              <td class="example-setting">
                <template v-if="field.fixed">固定 <code v-if="field.fixedValue!==undefined">{{ parameterValue(field.fixedValue) }}</code><span v-else>按接口约定</span></template>
                <template v-else-if="editable(field)">
                  <label v-if="!field.required" class="include-value">
                    <input type="checkbox" :aria-label="'在示例中发送 ' + field.name" :checked="included(field)" @change="toggle(field, $event)">
                    发送
                  </label>
                  <div v-if="included(field)" class="example-value">
                    <select v-if="fieldChoices(field).length" :value="editValue(field)" :aria-label="field.name + ' 示例值'" @change="update(field, $event)">
                      <option v-for="choice in fieldChoices(field)" :key="JSON.stringify(choice)" :value="JSON.stringify(choice)">{{ choiceTitle(field, choice) }}</option>
                    </select>
                    <input v-else-if="['string', 'file', 'integer', 'number'].includes(field.type)"
                      :type="['integer', 'number'].includes(field.type) ? 'number' : 'text'" :step="field.type==='integer' ? 1 : 'any'"
                      :value="editValue(field)" :aria-label="field.name + ' 示例值'"
                      :aria-invalid="!!fieldError(field)" :aria-describedby="fieldError(field) ? errorId(index) : undefined"
                      @input="update(field, $event)">
                    <textarea v-else rows="3" :value="editValue(field)" :aria-label="field.name + ' 示例值'"
                      :aria-invalid="!!fieldError(field)" :aria-describedby="fieldError(field) ? errorId(index) : undefined"
                      placeholder="JSON" @input="update(field, $event)"></textarea>
                    <small v-if="fieldError(field)" :id="errorId(index)" class="error" role="alert">{{ fieldError(field) }}</small>
                  </div>
                </template>
                <template v-else>可调整</template>
                <small v-if="constraints(field) && (!included(field) || !editable(field) || !fieldChoices(field).length)">{{ constraints(field) }}</small>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
    <p v-else-if="!guide.fieldsDeclared" class="guide-section">提供方尚未发布请求参数说明。</p>
    <section v-if="command" class="guide-section" aria-label="请求示例">
      <div class="guide-head">
        <h4>请求示例</h4>
        <button type="button" :disabled="invalid" @click="copy">复制示例</button>
      </div>
      <p v-if="invalid">修正参数取值后即可复制。</p>
      <p v-if="applicationKey">把已获授权的应用 Key 设置为 <code>APP_KEY</code> 后运行。</p>
      <p v-if="guide.transport==='MULTIPART'">将示例文件名替换成你的本地文件路径。</p>
      <p v-if="guide.transport==='WEBSOCKET'">Python 示例使用 <code>websocket-client</code>，连接后发送一条文本消息。</p>
      <p v-if="guide.transport==='MCP'">初始化后发送 <code>notifications/initialized</code>，再用 <code>tools/list</code> 查看工具、用 <code>tools/call</code> 调用。后续请求使用协商的协议版本，并带上服务返回的 <code>Mcp-Session-Id</code>。</p>
      <p v-if="protocol==='OPENAI_SPEECH'">音频保存到 <code>speech.audio</code>。</p>
      <pre class="guide-code"><code>{{ command }}</code></pre>
    </section>
  </details>
</template>

<style scoped>
.call-guide { margin-top: 16px; border-top: 1px solid var(--line); }
.call-guide summary { padding-block: 12px; color: var(--primary); cursor: pointer; font-weight: 600; }
.guide-section { margin: 8px 0 20px; }
.guide-head { display: flex; flex-wrap: wrap; gap: 8px 12px; align-items: center; justify-content: space-between; }
.guide-head h4 { margin: 0; }
.guide-head a, .guide-section p { font-size: 13px; }
.guide-section p { margin: 8px 0; color: var(--muted); }
.guide-code { margin: 10px 0 0; max-height: 460px; overflow: auto; white-space: pre; }
.parameter-table { overflow-x: auto; margin-top: 10px; }
.parameter-table table { width: 100%; text-align: left; }
.parameter-table td,.parameter-table th { vertical-align: top; min-width: 64px; }
.parameter-table tbody th { font-weight: 500; background: transparent; color: inherit; overflow-wrap: anywhere; }
.parameter-table tbody td:last-child { width: 40%; }
.parameter-table small { display: block; margin-top: 4px; color: var(--muted); font-weight: 400; }
.parameter-table small.error { color: var(--danger, #a52c28); }
.include-value { display: inline-flex; align-items: center; gap: 6px; }
.include-value input { margin: 0; }
.example-value { margin-top: 4px; min-width: 104px; }
.example-value select, .example-value input, .example-value textarea { width: 100%; }
.example-value textarea { min-height: 84px; font-size: 13px; font-family: var(--font-mono, monospace); }
</style>
