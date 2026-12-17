<script setup lang="ts">
import { watch } from 'vue';
import { api, query } from '../api';
import { isAdmin } from '../state';
import { useRemote } from '../useRemote';

type SharedRule = {
  id: string;
  title: string;
  name: string;
  enabled: boolean;
  conditions: { ingress?: string[]; domain?: string[]; service?: string[] };
};
const props = defineProps<{ target: string; hideManagementLink?: boolean }>();
const rules = useRemote(signal => api<SharedRule[]>('/platform/gateway/configurations/shared-rules/route?' + query({
  target: props.target,
}), { signal }));
watch(() => props.target, rules.load, { immediate: true });
</script>

<template>
  <div v-if="rules.data.value?.length" class="inherited-governance">
    <h3>此接口关联的共享规则</h3>
    <ul>
      <li v-for="rule in rules.data.value" :key="rule.id">
        <strong>{{ rule.name }}</strong> <span>{{ rule.title }} · {{ rule.enabled ? '已启用' : '已停用' }}</span>
        <p v-if="!Object.keys(rule.conditions).length">平台默认</p>
        <p v-else>
          <span v-if="rule.conditions.ingress?.length">所选接口</span>
          <span v-if="rule.conditions.domain?.length">域名 {{ rule.conditions.domain.join('、') }}</span>
          <span v-if="rule.conditions.service?.length">上游 {{ rule.conditions.service.join('、') }}</span>
        </p>
      </li>
    </ul>
    <p class="small muted">请求同时满足已设置的条件时，应用对应规则。</p>
    <RouterLink v-if="isAdmin&&!hideManagementLink" to="/admin/resources?section=governance&amp;range=SCOPED">维护共享规则</RouterLink>
  </div>
  <div v-else-if="rules.error.value" class="notice warn">
    暂时无法确认共享规则。<button type="button" @click="rules.load">重新读取</button>
  </div>
</template>

<style scoped>
.inherited-governance{margin:20px 0;padding:14px 16px;border:1px solid var(--line);border-radius:6px}
h3{margin:0 0 12px;font-size:15px}
ul{padding-inline-start:18px;margin:0}
li+li{margin-top:10px}
li p{margin:4px 0 0;display:flex;flex-wrap:wrap;gap:8px;font-size:13px;color:var(--muted)}
</style>
