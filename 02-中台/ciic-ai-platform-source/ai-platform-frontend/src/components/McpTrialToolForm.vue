<script setup lang="ts">
import {computed, ref, watch} from 'vue';
import {mcpTrialArguments, toolTypeLabels, type TrialTool} from '../mcpTrialTools';
const props = defineProps<{ tools: TrialTool[]; hasMore: boolean; disabled: boolean; running: boolean }>();
const emit = defineEmits<{ invoke: [name: string, args: Record<string,unknown>]; advanced: [name: string] }>();
const selected = ref('');
const values = ref(new Map<string,string>());
const issue = ref<{error:string;field:string}>();
const active = computed(() => props.tools.find(tool => tool.name === selected.value));
watch(() => props.tools, tools => { selected.value = tools.length === 1 ? tools[0]!.name : ''; }, {immediate:true});
watch(selected, () => { values.value.clear(); issue.value = undefined; });
function change(name:string, value:string) {
  values.value.set(name,value);
  if (issue.value?.field === name) issue.value = undefined;
}
function submit(event:Event) {
  const tool = active.value;
  if (!tool?.parameters || props.disabled || props.running) return;
  const result = mcpTrialArguments(tool.parameters,values.value);
  if ('error' in result) {
    issue.value = result;
    [...(event.currentTarget as HTMLFormElement).querySelectorAll<HTMLElement>('[data-parameter]')]
      .find(field => field.dataset.parameter === result.field)?.focus();
    return;
  }
  issue.value = undefined;
  emit('invoke',tool.name,result.args);
}
</script>

<template>
  <form aria-label="工具试用" class="stack" @submit.prevent="submit">
    <label class="field">选择工具
      <select v-model="selected" :disabled="running">
        <option value="" disabled>请选择要试用的工具</option>
        <option v-for="tool in tools" :key="tool.name" :value="tool.name">{{tool.name}}</option>
      </select>
    </label>
    <p v-if="hasMore" class="small muted">当前仅显示第一页工具，可在高级请求中继续查询。</p>
    <template v-if="active">
      <p v-if="active.description" class="muted">{{active.description}}</p>
      <template v-if="active.parameters">
        <p v-if="!active.parameters.length" class="small muted">此工具不需要填写参数。</p>
        <label v-for="field in active.parameters" :key="field.name" class="field">
          <span>{{field.name}} · {{field.required ? '必填' : '选填'}} · {{toolTypeLabels[field.type]}}</span>
          <small v-if="field.description">{{field.description}}</small>
          <select v-if="field.type==='boolean'" :data-parameter="field.name" :value="values.get(field.name) ?? ''"
            :aria-invalid="issue?.field === field.name || undefined" :disabled="running"
            @change="change(field.name, ($event.target as HTMLSelectElement).value)">
            <option value="">未选择</option><option value="true">是</option><option value="false">否</option>
          </select>
          <textarea v-else-if="field.type==='object'||field.type==='array'" :data-parameter="field.name" rows="3" spellcheck="false"
            :placeholder="field.type==='object'?'{}':'[]'" :value="values.get(field.name) ?? ''"
            :aria-invalid="issue?.field === field.name || undefined" :disabled="running"
            @input="change(field.name, ($event.target as HTMLTextAreaElement).value)"/>
          <input v-else :data-parameter="field.name" :value="values.get(field.name) ?? ''"
            :inputmode="field.type==='integer'?'numeric':field.type==='number'?'decimal':undefined"
            :aria-invalid="issue?.field === field.name || undefined" :disabled="running"
            @input="change(field.name, ($event.target as HTMLInputElement).value)">
        </label>
        <p v-if="issue" class="error" role="alert">{{issue.error}}</p>
        <div class="actions"><button class="primary" type="submit" :disabled="disabled||running">调用工具</button></div>
      </template>
      <template v-else>
        <p class="small muted">此工具的参数需要用 JSON 填写。</p>
        <div class="actions"><button type="button" :disabled="running" @click="emit('advanced',active.name)">在高级请求中填写</button></div>
      </template>
    </template>
  </form>
</template>
