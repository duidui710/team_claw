<script setup lang="ts">
import { computed, ref } from 'vue';

type Metric = 'calls' | 'successRate' | 'totalTokens' | 'confirmedCost'
  | 'httpAverageDurationMs' | 'modelAverageFirstOutputMs' | 'modelPostFirstTokenRate';
const props = defineProps<{ buckets: any[]; metric: Metric; title: string; color: string; unit: string }>();
const emit = defineEmits<{ point: [bucket: any] }>();
const tip = ref('');
const performanceSamples: Partial<Record<Metric, string>> = {
  httpAverageDurationMs: 'httpDurationSamples',
  modelAverageFirstOutputMs: 'modelFirstOutputSamples',
  modelPostFirstTokenRate: 'modelRateSamples',
};
const sampleKey = computed(() => performanceSamples[props.metric]);

function value(bucket: any) {
  const raw = bucket[props.metric];
  if (raw == null || (props.metric === 'confirmedCost' && Number(bucket.pricedCalls) === 0)) return null;
  const n = Number(raw);
  return Number.isFinite(n) ? n : null;
}
const maximum = computed(() => props.metric === 'successRate' ? 100
  : Math.max(props.metric === 'confirmedCost' ? 0.0002 : 2, Math.max(0, ...props.buckets.map(value).filter(n => n !== null)) * 1.15));
const x = (i: number) => 72 + i * 598 / Math.max(1, props.buckets.length - 1);
const y = (v: number) => 230 - v / maximum.value * 202;
function label(v: number) {
  if (props.metric === 'confirmedCost') return v.toFixed(4);
  if (props.metric === 'successRate') return v.toFixed(1) + '%';
  return v.toLocaleString('zh-CN', { maximumFractionDigits: props.metric === 'modelPostFirstTokenRate' ? 1 : 0 });
}
const segments = computed(() => {
  let line = '';
  const paths: string[] = [];
  props.buckets.forEach((bucket, i) => {
    const v = value(bucket);
    if (v === null) {
      if (line) paths.push(line);
      line = '';
    } else line += (line ? ' L ' : 'M ') + x(i) + ' ' + y(v);
  });
  if (line) paths.push(line);
  return paths;
});
function text(bucket: any) {
  const v = value(bucket);
  const samples = sampleKey.value ? bucket[sampleKey.value] : undefined;
  const count = samples === undefined ? bucket.calls + ' 次调用' : samples + ' 个样本';
  return bucket.bucket + ' · ' + props.title + ' ' + (v === null ? '无可靠数据' : label(v)) + ' · ' + count;
}
</script>
<template><section class="panel trend-chart"><h2>{{title}}</h2><svg viewBox="0 0 700 270" role="group" :aria-label="title+'趋势，可聚焦或点击数据点查看对应调用'"><text x="72" y="13" font-size="12">{{unit}}</text><g v-for="t in [0,.5,1]" :key="t"><line x1="72" x2="670" :y1="y(maximum*t)" :y2="y(maximum*t)" stroke="var(--line)"/><text x="60" :y="y(maximum*t)+4" font-size="12" text-anchor="end">{{label(maximum*t)}}</text></g><path v-for="(s,i) in segments" :key="i" :d="s" fill="none" :stroke="color" stroke-width="2"/><g v-for="(b,i) in buckets" :key="b.bucket"><text v-if="i===0||i===buckets.length-1||i%Math.max(1,Math.ceil(buckets.length/7))===0" :x="x(i)" y="255" text-anchor="middle" font-size="12">{{b.bucket.slice(5).replace('T',' ')}}</text><circle v-if="!sampleKey || value(b)!==null" :cx="x(i)" :cy="value(b)===null?230:y(value(b)!)" r="5" :fill="value(b)===null?'white':color" :stroke="value(b)===null?'var(--control-line)':color" tabindex="0" role="button" :aria-label="text(b)+'，查看明细'" @pointerover="tip=text(b)" @focus="tip=text(b)" @click="emit('point',b)" @keydown.enter="emit('point',b)" @keydown.space.prevent="emit('point',b)"><title>{{text(b)}}</title></circle></g></svg><p class="chart-tooltip" :class="{'has-point':tip}" aria-live="polite">{{tip}}</p><slot/></section></template>

<style scoped>
.chart-tooltip { min-height: 32px; margin-bottom: 4px; background: transparent; }
.chart-tooltip.has-point { background: var(--primary-wash); }
</style>
