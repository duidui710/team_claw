<script setup lang="ts">
import { computed } from 'vue';

type RouteInterface = {
  nativeAiProvider?: string;
  aiRouting?: { logicalModel?: string };
  operation?: { method?: string; source?: string; jsonField?: string; jsonValue?: string };
};
const props = defineProps<{ configuration: RouteInterface; published: boolean }>();
const operation = computed(() => props.configuration.operation);
const selector = computed(() => {
  const value = operation.value;
  if (!value?.jsonField || !value.jsonValue) return '';
  const source = value.source === 'QUERY' ? '查询参数' : value.source === 'MULTIPART' ? '表单字段' : '请求正文';
  return `${value.method || 'POST'} · ${source} · ${value.jsonField} = ${value.jsonValue}`;
});
// Official names and introductions match the Higress 2.2.5 Chinese plugin catalog.
const keyAuth = { name: 'Key 认证', description: '基于 API Key 实现身份认证和鉴权。' };
const aiProxy = { name: 'AI 代理', description: '实现了基于 OpenAI API 规范的代理功能，通过统一的接口调用不同的 AI 服务提供商。' };
const aiStatistics = { name: 'AI 统计', description: '提供了对 token 用量的统计信息，包括日志、监控以及告警。' };
</script>

<template>
  <section class="system-plugins" aria-labelledby="system-plugins-title">
    <header><h2 id="system-plugins-title">系统插件</h2><span class="tag">只读</span></header>
    <p class="muted">{{published ? '当前发布版本的插件配置' : '本版本发布时将生成的插件配置'}}</p>
    <div class="plugin-group">
      <h3>Higress 原生</h3>
      <dl>
        <div><dt>{{keyAuth.name}}</dt><dd>{{keyAuth.description}}</dd></div>
        <div v-if="configuration.nativeAiProvider || configuration.aiRouting"><dt>{{aiProxy.name}}</dt><dd>{{aiProxy.description}}</dd></div>
        <div v-if="configuration.nativeAiProvider"><dt>{{aiStatistics.name}}</dt><dd>{{aiStatistics.description}}</dd></div>
      </dl>
    </div>
    <div class="plugin-group">
      <h3>平台自定义</h3>
      <dl>
        <div><dt>调用记录采集 · 客户端侧</dt><dd>记录客户端请求和最终响应。</dd></div>
        <div><dt>调用记录采集 · 上游侧</dt><dd>记录上游请求和响应，与客户端侧合为一次调用记录。</dd></div>
        <div><dt>应用身份边界清理</dt><dd>清理外部请求传入的内部身份字段。</dd></div>
        <div><dt>应用身份边界校验</dt><dd>校验通过 Key 认证后的应用身份。</dd></div>
        <div v-if="selector"><dt>按接口匹配请求</dt><dd>根据请求路径、方法和字段选择接口。<small class="plugin-setting">本接口：<code>{{selector}}</code></small></dd></div>
        <div v-if="selector"><dt>接口匹配校验</dt><dd>核对请求字段是否与选中接口的匹配条件一致。</dd></div>
      </dl>
    </div>
  </section>
</template>

<style scoped>
.system-plugins{border:1px solid #dce5ef;border-radius:8px;padding:16px 20px;margin-bottom:16px;background:#f8fafc}
header{display:flex;align-items:center;gap:10px} h2{font-size:16px;margin:0} h3{font-size:14px;margin:0 0 5px}
p{margin:7px 0 10px} .plugin-group+.plugin-group{margin-top:14px}
dl{margin:0} dl>div{display:grid;grid-template-columns:190px 1fr;gap:12px;padding:8px 0;border-top:1px solid #e4eaf1}
dt{font-weight:600} dd{margin:0} code{overflow-wrap:anywhere} .plugin-setting{display:block;margin-top:4px;color:#536477}
</style>
