<script setup lang="ts">
import {computed, nextTick, onUnmounted, ref, watch} from 'vue';
import {api} from '../api';
import {emptyRestTool, maxRestTools, restMcpHasDifferentSource, restToolRows, restToolWithSource, type RestTool, type RestTools} from '../rest-mcp';
import {ruleFields} from '../policyRules';
import RuleRows from './RuleRows.vue';
import UpstreamSelect from './UpstreamSelect.vue';

const props = defineProps<{ config?: RestTools; upstreamPath?: string | null; defaultUpstreamId?: string; defaultUpstreamName?: string; readonly: boolean }>();
const emit = defineEmits<{ change: [config: RestTools | undefined, path: string | null] }>();
const tools = computed(() => restToolRows(props.config, props.upstreamPath));
const usesLegacyPath = computed(() => !!props.config && !('tools' in props.config));
const root = ref<HTMLElement>();
const editingSource = ref<number>();
const sourceNames = ref(new Map<string, string | null>());
const pendingNames = new Map<string, AbortController>();
const multiSource = computed(() => restMcpHasDifferentSource(props.config, props.defaultUpstreamId));
const sourceIds = computed(() => [...new Set(tools.value.flatMap(tool => tool.upstreamId && tool.upstreamId !== props.defaultUpstreamId ? [tool.upstreamId] : []))].sort().join(','));
watch(sourceIds, ids => {
  const current = new Set(ids.split(',').filter(Boolean));
  for (const [id, controller] of pendingNames) if (!current.has(id)) {
    controller.abort();
    pendingNames.delete(id);
  }
  for (const id of current) {
    if (pendingNames.has(id) || sourceNames.value.has(id)) continue;
    const controller = new AbortController();
    pendingNames.set(id, controller);
    void api<{name?: string}>(`/upstreams/options/${encodeURIComponent(id)}`, {signal: AbortSignal.any([controller.signal, AbortSignal.timeout(10000)])})
      .then(row => { if (!controller.signal.aborted) sourceNames.value.set(id, row.name || null); })
      .catch(() => { if (!controller.signal.aborted) sourceNames.value.set(id, null); })
      .finally(() => { if (pendingNames.get(id) === controller) pendingNames.delete(id); });
  }
}, {immediate: true});
onUnmounted(() => { for (const controller of pendingNames.values()) controller.abort(); });
function sourceText(tool: RestTool) {
  const id = tool.upstreamId;
  if (!id) return props.defaultUpstreamName ? `沿用默认服务「${props.defaultUpstreamName}」` : '沿用接口的默认上游服务';
  const name = id === props.defaultUpstreamId && props.defaultUpstreamName ? props.defaultUpstreamName : sourceNames.value.get(id);
  return name ? `指定服务「${name}」` : name === undefined && id !== props.defaultUpstreamId ? '正在读取指定服务…' : '未能读取指定服务名称';
}
async function chooseSource(index: number, id?: string) {
  if (usesLegacyPath.value) return;
  editingSource.value = undefined;
  emit('change', {tools: tools.value.map((tool, i) => i === index ? restToolWithSource(tool, id) : tool)}, null);
  await focusSourceButton(index);
}
async function focusSourceButton(index: number) {
  await nextTick();
  root.value?.querySelector<HTMLButtonElement>(`[data-source-button="${index}"]`)?.focus();
}
async function openSourcePicker(index: number) {
  editingSource.value = index;
  await nextTick();
  root.value?.querySelector<HTMLSelectElement>(`[data-source-picker="${index}"] select`)?.focus();
}
async function cancelSourcePicker(index: number) {
  editingSource.value = undefined;
  await focusSourceButton(index);
}
function removeTool(index: number) {
  editingSource.value = undefined;
  emit('change', {tools: tools.value.filter((_, i) => i !== index)}, null);
}
function changeMode(value: string) {
  editingSource.value = undefined;
  if (value === 'http') emit('change', {tools: [{...emptyRestTool(), path: props.upstreamPath ?? ''}]}, null);
  else emit('change', undefined, '');
}
function changeTool(index: number, updates: Partial<RestTool>) {
  const rows = tools.value.map((tool, i) => i === index ? {...tool, ...updates} : tool);
  if (usesLegacyPath.value) {
    const {name, description, arguments: args, path} = rows[0]!;
    emit('change', {toolName: name, description, arguments: args}, path);
  } else emit('change', {tools: rows}, null);
}
async function addTool() {
  if (tools.value.length >= maxRestTools) return;
  const index = tools.value.length;
  editingSource.value = undefined;
  emit('change', {tools: [...tools.value, emptyRestTool()]}, null);
  await nextTick();
  root.value?.querySelector<HTMLInputElement>(`[data-tool-name="${index}"]`)?.focus();
}
</script>

<template>
  <div ref="root" class="mcp-tools">
    <label class="field">接入方式
      <select :value="config ? 'http' : 'direct'" :disabled="readonly" @change="changeMode(($event.target as HTMLSelectElement).value)">
        <option value="direct">直连 MCP 服务</option>
        <option value="http">把 HTTP 接口开放为 MCP 工具</option>
      </select>
    </label>
    <template v-if="config">
      <h3>工具列表</h3>
      <p class="small muted">默认沿用接口的上游服务。每个工具通过 POST 请求自己的 HTTP 路径，参数放在 JSON 正文中。</p>
      <p v-if="multiSource" class="notice" role="status">这些工具使用不同的上游服务。可以保存草稿，暂不能发布或网页试用。保存草稿不会影响已上线版本。</p>
      <p v-if="usesLegacyPath && !readonly" class="small muted">这是旧版单工具配置。直接修改会保留原转发方式；添加第二个工具后将改为分别按工具路径转发。</p>
      <section v-for="(tool, index) in tools" :key="index" class="tool-row" :aria-label="`工具 ${index + 1}`">
        <div class="tool-heading">
          <strong>工具 {{index + 1}}<template v-if="tool.name"> · {{tool.name}}</template></strong>
          <button v-if="!readonly && tools.length > 1" type="button" :aria-label="`移除工具 ${tool.name || index + 1}`"
            @click="removeTool(index)">移除工具</button>
        </div>
        <div class="grid two">
          <label class="field">工具名称
            <input :data-tool-name="index" :value="tool.name" :readonly="readonly" placeholder="lookup" maxlength="64" required
              @input="changeTool(index, {name: ($event.target as HTMLInputElement).value})">
            <small>以英文字母开头，可用数字、点、下划线和连字符。</small>
          </label>
          <label class="field">HTTP 路径
            <input :value="tool.path" :readonly="readonly" placeholder="/lookup" maxlength="256" required
              @input="changeTool(index, {path: ($event.target as HTMLInputElement).value})">
            <small>只填路径，不填域名或查询参数。</small>
          </label>
        </div>
        <div class="tool-source">
          <p class="small"><strong>上游服务：</strong><span>{{sourceText(tool)}}</span></p>
          <template v-if="!readonly && !usesLegacyPath">
            <template v-if="editingSource === index">
              <UpstreamSelect :data-source-picker="index" :model-value="tool.upstreamId" :label="`工具 ${index + 1} 的上游服务`" for-rest-mcp-member
                @update:model-value="chooseSource(index, $event)"/>
              <button type="button" @click="cancelSourcePicker(index)">取消选择</button>
            </template>
            <template v-else>
              <button type="button" :data-source-button="index" @click="openSourcePicker(index)">{{tool.upstreamId ? '更换服务' : '为此工具指定服务'}}</button>
              <button v-if="tool.upstreamId" type="button" @click="chooseSource(index)">恢复使用默认服务</button>
            </template>
          </template>
        </div>
        <label class="field">工具说明
          <textarea :value="tool.description" :readonly="readonly" rows="2" placeholder="说明这个工具能做什么、何时使用" maxlength="2048" required
            @input="changeTool(index, {description: ($event.target as HTMLTextAreaElement).value})"/>
        </label>
        <details :open="tool.arguments.length > 0 || undefined">
          <summary>工具参数（{{tool.arguments.length}}）</summary>
          <RuleRows v-if="!readonly" :model-value="tool.arguments" :fields="ruleFields['restMcp.arguments']!" label="参数"
            @update:model-value="changeTool(index, {arguments: $event})"/>
          <dl v-else-if="tool.arguments.length" class="tool-args">
            <template v-for="arg in tool.arguments" :key="arg.name">
              <dt><code>{{arg.name}}</code> · {{arg.required ? '必填' : '选填'}}</dt>
              <dd>{{argumentType(arg.type)}}<template v-if="arg.description">：{{arg.description}}</template></dd>
            </template>
          </dl>
          <p v-else class="small muted">此工具不需要参数。</p>
        </details>
      </section>
      <button v-if="!readonly" :disabled="tools.length >= maxRestTools" type="button" @click="addTool">添加工具</button>
      <span v-if="!readonly && tools.length >= maxRestTools" class="small muted"> 已达 {{maxRestTools}} 个工具上限。</span>
    </template>
  </div>
</template>

<script lang="ts">
import {optionLabels} from '../policyRules';
function argumentType(type: string) { return optionLabels[type] || type; }
</script>

<style scoped>
.mcp-tools{margin:0 0 20px}
.tool-row{margin:12px 0;padding:16px;border:1px solid var(--line);border-radius:var(--control-radius);background:var(--surface-inset)}
.tool-heading{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:12px}
.tool-source{margin-bottom:16px}
.tool-source p{margin:0 0 8px}
.tool-source button + button{margin-left:8px}
.tool-args{display:grid;grid-template-columns:max-content 1fr;gap:8px 16px}
.tool-args dd{margin:0}
</style>
