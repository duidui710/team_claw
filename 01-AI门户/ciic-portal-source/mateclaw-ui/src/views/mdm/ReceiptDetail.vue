<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { date, endpoint, useRead, type Receipt } from './audit'
const props = defineProps<{ receipt: Receipt; failedOnly: boolean }>()
interface Item { pkId: string; code: string; version: string; outcome: string; evidence: string; current: string }
const labels: Record<string,string> = {
  CREATED: '新增', UPDATED: '更新', OLDER_IGNORED: '忽略旧版本', DUPLICATE: '重复', SUCCESS: '成功',
  VERSION_CONFLICT: '同版本内容冲突', PK_CONFLICT: '批次内 pkId 冲突', STORAGE: '存储失败',
  MISSING_FIELD: '缺少字段', UNKNOWN_VALUE: '未识别的值', FAILED: '处理失败', UNKNOWN: '无法解析',
}
const { data, loading, error, load } = useRead<{ unavailable: boolean; rows: Item[] }>()
const query = ref('')
const outcome = ref('')
const evidence = ref(props.failedOnly ? 'failed' : '')
const page = ref(1)
const filtered = computed(() => (data.value?.rows || []).filter(row =>
  (!outcome.value || outcome.value === row.outcome) &&
  (!evidence.value || (evidence.value === 'failed' ? !!row.evidence : row.evidence === evidence.value)) &&
  (!query.value || [row.code,row.pkId,row.version].includes(query.value.trim()))))
const refresh = () => load(endpoint + 'receipts/' + props.receipt.request_id)
watch(() => props.receipt.request_id, refresh, { immediate: true })
watch([query,outcome,evidence], () => { page.value = 1 })
</script>
<template>
  <h2>请求明细</h2>
  <dl>
    <dt>批次</dt><dd>{{ receipt.batch_id || '未提供' }}</dd>
    <dt>requestId</dt><dd>{{ receipt.request_id }}</dd>
    <dt>接收时间</dt><dd>{{ date(receipt.received_at) }} · HTTP {{ receipt.http_status }}</dd>
  </dl>
  <p v-if="loading">正在读取回执…</p>
  <p v-else-if="error" role="alert">{{ error }} <button @click="refresh">重试</button></p>
  <p v-else-if="data?.unavailable" class="note">没有可解析的明细，需按请求编号核对历史日志。</p>
  <template v-else>
    <div class="tools">
      <input v-model="query" placeholder="精确查 pkId / CODE / VERSION" />
      <select v-model="outcome" aria-label="处理类型"><option value="">全部处理结果</option><option v-for="(label,key) in labels" :key="key" :value="key">{{ label }}</option></select>
      <select v-model="evidence" aria-label="核对状态">
        <option value="">全部明细</option><option value="failed">历史失败及待核对</option>
        <option value="PENDING">待核对</option><option value="SUPERSEDED">已被新版覆盖</option>
      </select>
    </div>
    <p>旧回执缺少唯一标识时显示“—”。新版覆盖只表示当前入库版本更高。</p>
    <div v-for="(item,idx) in filtered.slice((page-1)*20,page*20)" :key="idx" class="note">
      <b>{{ labels[item.outcome] }}</b>
      <span v-if="item.evidence" class="pill" :class="{ warn: item.evidence === 'PENDING' }">{{ item.evidence === 'SUPERSEDED' ? '已被新版覆盖' : '待核对' }}</span>
      <p>pkId {{ item.pkId || '—' }} · CODE {{ item.code || '—' }}</p>
      <p>VERSION {{ item.version || '—' }} <span v-if="item.current"> · 当前版本 {{ item.current }}</span></p>
    </div>
    <footer>共 {{ filtered.length }} 条 <button :disabled="page === 1" @click="page--">上一页</button>{{ page }}<button :disabled="page*20 >= filtered.length" @click="page++">下一页</button></footer>
  </template>
</template>
