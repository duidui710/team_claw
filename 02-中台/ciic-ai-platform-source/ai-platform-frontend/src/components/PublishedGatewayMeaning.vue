<script setup lang="ts">
import { ref, watch } from 'vue';
import { api } from '../api';

type PublishedRoute = {
  configuration: Record<string, unknown>;
  platformDisplay?: {
    status: 'MATCHED' | 'MISMATCH' | 'UNVERIFIED';
    label: string;
    source?: string;
    method?: string;
    path?: string;
    selector?: { location: string; field: string; value: string; formLabel: string };
  };
};
const props = defineProps<{ route: string; revision?: string }>();
const document = ref<PublishedRoute>(), loading = ref(false), failed = ref(false), attempts = ref(0);
watch(() => [props.route, props.revision, attempts.value] as const, async ([route], _, cleanup) => {
  const controller = new AbortController();
  cleanup(() => controller.abort());
  document.value = undefined;
  failed.value = false;
  loading.value = !!route;
  if (!route) return;
  try {
    const result = await api<PublishedRoute>('/platform/gateway/routes/' + encodeURIComponent(route) + '/configuration', {
      signal: controller.signal,
    });
    if (!controller.signal.aborted) document.value = result;
  } catch {
    if (!controller.signal.aborted) failed.value = true;
  } finally {
    if (!controller.signal.aborted) loading.value = false;
  }
}, { immediate: true });
</script>

<template>
  <section v-if="route" class="published-gateway" aria-label="网关已发布配置">
    <h3>网关已发布配置 <span>只读，不随草稿变化</span></h3>
    <p v-if="loading" role="status">正在核对网关配置…</p>
    <p v-else-if="failed" role="status">暂时无法读取网关配置。 <button type="button" @click="attempts++">重试</button></p>
    <template v-else-if="document">
      <p v-if="!document.platformDisplay || document.platformDisplay.status === 'UNVERIFIED'">当前运行资源的归属待核实。</p>
      <template v-else>
        <p><strong>{{document.platformDisplay.label}}</strong> · {{document.platformDisplay.source}}</p>
        <p v-if="document.platformDisplay.status === 'MISMATCH'" class="mismatch">网关匹配配置与发布记录不一致，不推断实际业务条件。</p>
        <template v-else>
          <p class="scope-note">已核对市场定义的匹配条件；网关高级条件见技术详情。这里不验证转发或上游连通性。</p>
          <p><code>{{[document.platformDisplay.method, document.platformDisplay.path].filter(Boolean).join(' ')}}</code></p>
          <p v-if="document.platformDisplay.selector">
            {{document.platformDisplay.selector.formLabel}}：{{document.platformDisplay.selector.location}}
            <code>{{document.platformDisplay.selector.field}} = {{document.platformDisplay.selector.value}}</code>（精确匹配）
          </p>
        </template>
      </template>
      <details :key="route">
        <summary>技术详情（只读）</summary>
        <p>网关路由：<code>{{route}}</code></p>
        <pre>{{ JSON.stringify(document.configuration, null, 2) }}</pre>
      </details>
    </template>
  </section>
</template>

<style scoped>
.published-gateway { padding: 14px 18px; margin-block: 0 16px; border: 1px solid #dce5ef; border-radius: 8px; background: #f7faff; }
h3 { margin: 0 0 8px; font-size: 15px; }
h3 span { font-size: 12px; margin-inline-start: 6px; font-weight: normal; color: #526174; }
p { margin: 4px 0; }
summary { margin-top: 8px; cursor: pointer; }
.mismatch { color: #954d16; }
pre { max-height: 280px; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
