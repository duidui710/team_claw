<script setup lang="ts">
import { publishedConfigurationLink } from '../published-configuration';
import GatewayRouteEditor from './GatewayRouteEditor.vue';
defineProps<{routes:any[],plugins?:any[]}>();
const protocols:Record<string,string>={HTTP:'HTTP 服务',MODEL:'模型服务',MCP:'MCP 工具'};
function pathType(value:string){return ({Exact:'精确匹配',Prefix:'前缀匹配',ImplementationSpecific:'自定义匹配',FullPathRegex:'完整路径匹配（正则）'} as Record<string,string>)[value]||value}
</script>
<template><div class="gateway-details"><section v-for="r in routes" :key="r.name" class="panel"><div class="head"><h3 v-if="r.publicationInterface">市场接口：{{r.publicationInterface.key}}</h3><h3 v-else>{{r.name}}</h3><RouterLink v-if="publishedConfigurationLink(r)" :to="publishedConfigurationLink(r)!">管理配置</RouterLink><GatewayRouteEditor v-else-if="!r.managed&&!r.internal" :name="r.name"/></div><p><span class="tag">{{r.internal?'内部辅助接口':r.managed?'能力发布':'管理员维护'}}</span></p><dl>
<template v-if="r.publicationInterface">
  <dt>市场协议</dt><dd>{{protocols[r.publicationInterface.protocol] || r.publicationInterface.protocol}}</dd>
  <dt>市场发布路径</dt><dd><code>{{r.publicationInterface.publishedPath}}</code></dd>
  <dt>原生路由名</dt><dd><code>{{r.name}}</code></dd>
  <template v-if="r.consoleLocation==='AI_ROUTE_MANAGEMENT'"><dt>Higress 位置</dt><dd>AI 网关管理 → AI 路由管理</dd></template>
  <template v-else-if="r.consoleLocation==='ROUTE_MANAGEMENT'"><dt>Higress 位置</dt><dd>路由管理</dd></template>
</template>
<dt>实际入口规则</dt><dd v-for="p in r.paths" :key="p.host+p.path"><strong>{{pathType(p.pathType)}}</strong> <code>{{p.host||'任意域名'}} {{p.path}}</code></dd><template v-if="r.nativeKind==='AiRoute'"><dt>AI 服务提供者</dt><dd>{{r.destination?.join('、')||'未配置'}}</dd><dt>请求方法</dt><dd>{{r.methods?.join('、')||'无精确方法限制'}}</dd><dt>原生跨域策略</dt><dd>{{r.corsEnabled?'已启用':'未启用'}}</dd></template><template v-else><dt>目标服务</dt><dd><pre>{{r.destination||'由服务发现规则解析'}}</pre></dd><dt>路径改写</dt><dd>{{r.rewrite||'未配置'}}</dd></template></dl><details v-if="r.nativeKind!=='AiRoute'"><summary>完整路由配置（凭据已隐藏）</summary><p class="small muted">实时读取。精确匹配、请求头、方法、上游Host、超时及其他已设置项均在下方保留。</p><pre>{{JSON.stringify(r.annotations,null,2)}}</pre></details></section><section v-if="plugins?.length" class="panel"><h3>实际治理配置</h3><p class="small muted">默认配置与各范围覆盖分别展示；规则按当前生效范围执行。凭据隐藏，不提供原文导出。</p><details v-for="p in plugins" :key="p.name"><summary>{{p.name}} · {{p.defaultDisabled?'默认关闭':'默认开启'}} · {{p.failStrategy}}</summary><p>执行阶段 {{p.phase}}，优先级 {{p.priority}}</p><h4>默认配置</h4><pre>{{JSON.stringify(p.configuration,null,2)}}</pre><h4>范围与覆盖配置</h4><pre>{{JSON.stringify(p.scopes,null,2)}}</pre><details v-if="p.definition"><summary>完整运行定义（凭据已隐藏）</summary><pre>{{JSON.stringify(p.definition,null,2)}}</pre></details></details></section></div></template>
<style scoped>dl{display:grid;grid-template-columns:100px minmax(0,1fr);gap:12px}dt{color:var(--muted,#667)}dd{margin:0;overflow-wrap:anywhere}pre{white-space:pre-wrap;overflow-wrap:anywhere}details{padding:12px 0;border-top:1px solid #e4ebeb}summary{cursor:pointer}h4{margin:14px 0 6px}@media(max-width:600px){dl{grid-template-columns:1fr;gap:8px}}</style>
