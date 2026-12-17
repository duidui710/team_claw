<script setup lang="ts">
import { isAdmin } from '../state';

defineProps<{ capabilityId: string }>();
</script>

<template>
  <section class="panel capability-capture" aria-labelledby="capture-heading">
    <div class="head">
      <div>
        <h2 id="capture-heading">调用记录</h2>
        <p class="muted">在记录详情查看采集状态和已记录的请求、响应原文。</p>
      </div>
      <RouterLink class="button" :to="{ path: '/observations', query: { view: 'provided', capabilityId, tab: 'records' } }">查看此能力的调用</RouterLink>
    </div>
    <div v-if="isAdmin" class="capture-settings-line">
      <RouterLink to="/admin/resources?section=capture">平台采集服务设置</RouterLink>
    </div>
  </section>
</template>

<style scoped>
.capability-capture .head { margin-bottom:14px; }
.capability-capture h2 { margin-bottom:4px; }
.capture-settings-line { display:flex; gap:14px; flex-wrap:wrap; align-items:center; justify-content:space-between; border-top:1px solid var(--line); padding-top:14px; }
</style>
