<script setup lang="ts">
import type { CallMessage } from '../callContent';

defineProps<{ messages: CallMessage[] }>();
const roles: Record<string, string> = { user: '用户', assistant: '助手', system: '系统', developer: '开发者', tool: '工具', function: '函数' };
</script>

<template>
  <dl class="dialogue" aria-label="对话内容">
    <div v-for="(message, index) in messages" :key="index" class="dialogue-row">
      <dt>{{ Object.hasOwn(roles, message.role) ? roles[message.role] : message.role }}</dt>
      <dd>
        <details v-if="message.reasoning" class="thoughts">
          <summary>思考过程</summary>
          <p>{{ message.reasoning }}</p>
        </details>
        <p v-if="message.text">{{ message.text }}</p>
      </dd>
    </div>
  </dl>
</template>

<style scoped>
.dialogue { margin: 0; }
.dialogue-row { padding: 8px 0; display: grid; grid-template-columns: 4.5rem minmax(0, 1fr); gap: 12px; }
.dialogue-row dt { color: var(--secondary); font-size: 13px; font-weight: 600; line-height: 1.7; overflow-wrap: anywhere; }
.dialogue-row dd { margin: 0; min-width: 0; }
.dialogue-row p { margin: 0; max-width: 78ch; white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.7; }
.thoughts { color: var(--muted); margin: 0 0 5px; }
.thoughts summary { width: fit-content; cursor: pointer; font-size: 13px; }
.thoughts[open] summary { margin-bottom: 5px; }
</style>
