<script setup lang="ts">
import { computed, ref } from 'vue';
import type { ChatThinking } from '../published-call-guide';

const props = defineProps<{ modelValue?: ChatThinking; readonly?: boolean }>();
const emit = defineEmits<{ 'update:modelValue': [value: ChatThinking | undefined] }>();

const initiallyOpen = !!props.modelValue;
const addingEffort = ref(false);
const newLevel = ref('');
const levelError = ref('');
const levels = computed(() => props.modelValue?.effortValues || []);
const effortMode = computed(() => addingEffort.value || levels.value.length ? 'levels'
  : props.modelValue?.effortValues ? 'unavailable' : '');
const toggleAvailable = computed(() => props.modelValue?.toggleField && props.modelValue.toggleField !== 'UNAVAILABLE');

function patch(changes: Partial<ChatThinking>) {
  const values = { ...props.modelValue, ...changes };
  const next = Object.fromEntries(Object.entries(values).filter(([, value]) => value !== undefined));
  emit('update:modelValue', Object.keys(next).length ? next : undefined);
}

function setToggle(value: string) {
  const toggleField = (value || undefined) as ChatThinking['toggleField'];
  patch({ toggleField, defaultEnabled: toggleField && toggleField !== 'UNAVAILABLE'
    ? props.modelValue?.defaultEnabled : undefined });
}

function setEffortMode(mode: string) {
  addingEffort.value = mode === 'levels';
  levelError.value = '';
  if (!addingEffort.value) patch({ effortValues: mode === 'unavailable' ? [] : undefined, defaultEffort: undefined });
  else if (!levels.value.length) patch({ effortValues: undefined });
}

function addLevel() {
  const value = newLevel.value.trim();
  if (!/^[A-Za-z][A-Za-z0-9_-]{0,23}$/.test(value) || levels.value.includes(value)) {
    levelError.value = '填写一个未添加的档位，使用英文字母开头，最多 24 个字符。';
    return;
  }
  if (levels.value.length >= 12) return;
  patch({ effortValues: [...levels.value, value] });
  newLevel.value = '';
  levelError.value = '';
}

function removeLevel(value: string) {
  const remaining = levels.value.filter(item => item !== value);
  patch({ effortValues: remaining.length ? remaining : undefined,
    defaultEffort: props.modelValue?.defaultEffort === value ? undefined : props.modelValue?.defaultEffort });
  addingEffort.value = true;
  levelError.value = '';
}
</script>

<template>
  <details class="thinking-fields" :open="initiallyOpen">
    <summary>思考参数</summary>
    <p class="small muted">按上游实际支持的字段和档位填写。发布后，市场会用这些设置生成调用示例。</p>
    <fieldset :disabled="readonly" class="thinking-controls">
      <div>
        <label class="field">思考开关
          <select aria-label="思考开关" :value="modelValue?.toggleField || ''" @change="setToggle(($event.target as HTMLSelectElement).value)">
            <option value="">未声明</option>
            <option value="UNAVAILABLE">不可切换</option>
            <option value="enable_thinking">enable_thinking</option>
            <option value="chat_template_kwargs.enable_thinking">chat_template_kwargs.enable_thinking</option>
          </select>
        </label>
        <label v-if="toggleAvailable" class="field">思考开关默认值
          <select aria-label="思考开关默认值" :value="modelValue?.defaultEnabled === undefined ? '' : String(modelValue.defaultEnabled)"
            @change="patch({ defaultEnabled: ($event.target as HTMLSelectElement).value === '' ? undefined : ($event.target as HTMLSelectElement).value === 'true' })">
            <option value="">未声明</option><option value="true">开启</option><option value="false">关闭</option>
          </select>
        </label>
      </div>
      <div>
        <label class="field">思考强度
          <select aria-label="思考强度" :value="effortMode" @change="setEffortMode(($event.target as HTMLSelectElement).value)">
            <option value="">未声明</option><option value="unavailable">不可调</option><option value="levels">reasoning_effort</option>
          </select>
        </label>
        <template v-if="effortMode === 'levels'">
          <ul v-if="levels.length" class="level-list">
            <li v-for="level in levels" :key="level"><code>{{ level }}</code>
              <button v-if="!readonly" type="button" :aria-label="'移除档位 ' + level" @click="removeLevel(level)">×</button>
            </li>
          </ul>
          <div v-if="!readonly && levels.length < 12" class="level-entry">
            <input v-model="newLevel" aria-label="新档位" placeholder="例如 low" maxlength="24" @keydown.enter.prevent="addLevel">
            <button type="button" :disabled="!newLevel.trim()" @click="addLevel">添加档位</button>
          </div>
          <p v-if="levelError" class="small error" role="alert">{{ levelError }}</p>
          <label v-if="levels.length" class="field">思考强度默认值
            <select aria-label="思考强度默认值" :value="modelValue?.defaultEffort || ''"
              @change="patch({ defaultEffort: ($event.target as HTMLSelectElement).value || undefined })">
              <option value="">未声明</option>
              <option v-for="level in levels" :key="level" :value="level">{{ level }}</option>
            </select>
          </label>
        </template>
      </div>
    </fieldset>
  </details>
</template>

<style scoped>
.thinking-fields { margin-top: 16px; border-top: 1px solid var(--line); }
.thinking-fields summary { padding: 12px 0 4px; cursor: pointer; color: var(--primary); font-weight: 600; }
.thinking-controls { display: grid; grid-template-columns: repeat(auto-fit,minmax(min(100%, 270px),1fr)); gap: 16px; }
.thinking-controls > div { min-width: 0; }
.thinking-controls .field { margin-bottom: 10px; }
.level-entry { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; }
.level-entry input { flex: 1; min-width: 0; }
.level-entry button { flex-shrink: 0; }
.level-list { display: flex; flex-wrap: wrap; list-style: none; gap: 6px; margin: 0 0 10px; padding: 0; }
.level-list li { display: inline-flex; align-items: center; gap: 4px; padding: 2px 6px; border: 1px solid var(--line); border-radius: 5px; }
.level-list button { border: 0; background: none; min-height: 28px; min-width: 28px; padding: 0; color: var(--muted); }
</style>
