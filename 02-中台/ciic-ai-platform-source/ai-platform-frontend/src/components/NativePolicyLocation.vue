<script setup lang="ts">
import type { NativePolicyLocation } from '../nativeRoutePolicyEditor';

defineProps<{ resource?: NativePolicyLocation }>();
</script>

<template>
  <details v-if="resource" class="native-policy-location">
    <summary>对应的 Higress 插件：<code>{{ resource.name }}</code> · {{ resource.installed === false ? '尚未安装' : '已安装' }}</summary>
    <p class="small muted">Higress 超级管理员可在官方控制台按插件和路由核对；这里不打开或修改官方表单。</p>
    <dl class="small">
      <dt>命名空间</dt><dd><code>{{ resource.namespace }}</code></dd>
      <dt>影响范围</dt><dd>{{ resource.scope }}</dd>
      <dt>资源类型</dt><dd><code>{{ resource.kind }}</code></dd>
    </dl>
  </details>
  <p v-else class="small muted">当前连接未返回对应的 Higress 插件位置。</p>
</template>

<style scoped>
.native-policy-location { border-block: 1px solid var(--line); padding: 10px 0; margin: 12px 0; }
summary { cursor: pointer; overflow-wrap: anywhere; }
dl { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: 4px 12px; margin-bottom: 0; }
dd { margin: 0; overflow-wrap: anywhere; }
</style>
