<script setup lang="ts">
import { computed } from 'vue';
import { formatMilliseconds, formatResponseSize, formatTokenRate, postFirstTokenRate, type CallTiming } from '../callPerformance';

const props = defineProps<{ timing: CallTiming; model?: boolean; trial?: boolean; complete?: boolean }>();
const showRate = computed(() => props.model && props.complete && (props.trial || props.timing.firstOutputMs !== undefined));
const rate = computed(() => showRate.value ? postFirstTokenRate(props.timing) : undefined);
const unavailableRate = computed(() => {
  if (!props.timing.usage) return '缺少本次输出用量';
  if (props.timing.usage.outputTokens < 2) return '输出不足 2 Token';
  return props.timing.firstOutputMs === undefined ? '无流式计时' : '无可测间隔';
});
const tokens = new Intl.NumberFormat('zh-CN');
</script>

<template>
  <dl class="performance-facts" aria-label="调用性能">
    <div v-if="timing.durationMs!==undefined">
      <dt>{{ trial ? (complete ? '试用耗时' : '试用已耗时') : '网关耗时' }}</dt>
      <dd>{{ formatMilliseconds(timing.durationMs) }}</dd>
    </div>
    <div v-if="model && timing.firstOutputMs!==undefined">
      <dt :title="trial ? '从浏览器发起请求到收到首段模型输出，含流式思考内容' : '从网关收到请求到观测到首段模型输出，忽略空事件和用量事件'">首段输出耗时</dt>
      <dd>{{ formatMilliseconds(timing.firstOutputMs) }}</dd>
    </div>
    <div v-else-if="timing.firstBodyMs!==undefined">
      <dt>首段响应数据</dt><dd>{{ formatMilliseconds(timing.firstBodyMs) }}</dd>
    </div>
    <div v-if="trial && model && timing.firstTextMs!==undefined && timing.firstOutputMs!==timing.firstTextMs">
      <dt>首段可见回复</dt><dd>{{ formatMilliseconds(timing.firstTextMs) }}</dd>
    </div>
    <div v-if="trial && model && timing.usage">
      <dt title="输入用量由模型服务统计，可含对话模板和此前消息">上游输入 / 输出</dt>
      <dd>{{ tokens.format(timing.usage.inputTokens) }} / {{ tokens.format(timing.usage.outputTokens) }} Token</dd>
      <small v-if="timing.usage.reasoningTokens!==undefined">思考 {{ tokens.format(timing.usage.reasoningTokens) }} Token</small>
    </div>
    <div v-if="showRate">
      <dt title="用（上游报告的输出 Token − 1）除以观测到的首末输出间隔，分块和缓冲会影响估算。">后续输出速度（估算）</dt>
      <dd v-if="rate!==undefined">{{ formatTokenRate(rate) }}</dd>
      <dd v-else class="unavailable-rate">{{ unavailableRate }}</dd>
    </div>
    <div v-if="!model && timing.responseBytes!==undefined">
      <dt>{{ complete ? '响应大小' : '已接收' }}</dt><dd>{{ formatResponseSize(timing.responseBytes) }}</dd>
    </div>
  </dl>
</template>

<style scoped>
.performance-facts { display: flex; flex-wrap: wrap; align-items: baseline; gap: 10px 22px; margin: 12px 0 0; }
.performance-facts:empty { display: none; }
.performance-facts dt { color: var(--muted); font-size: 12px; }
.performance-facts dd { margin: 2px 0 0; font-size: 13px; font-weight: 600; font-variant-numeric: tabular-nums; }
.performance-facts .unavailable-rate { color: var(--muted); font-weight: 500; }
.performance-facts small { color: var(--muted); }
</style>
