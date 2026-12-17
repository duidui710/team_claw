<script setup lang="ts">
import { publishedConfigurationLink } from '../published-configuration';
import {computed,ref,watch} from 'vue';import {useRoute,useRouter} from 'vue-router';import {api,nativeErrorMessage} from '../api';import {useRemote} from '../useRemote';import RemoteState from '../components/RemoteState.vue';import GatewayRouteEditor from '../components/GatewayRouteEditor.vue';import GatewayBusinessRouteEditor from '../components/GatewayBusinessRouteEditor.vue';import GatewaySourceCreate from '../components/GatewaySourceCreate.vue';import GatewaySourceEditor from '../components/GatewaySourceEditor.vue';import GatewayConsumers from '../components/GatewayConsumers.vue';import GatewayServices from '../components/GatewayServices.vue';import GatewayConfigurations from '../components/GatewayConfigurations.vue';import GatewaySystemConfiguration from '../components/GatewaySystemConfiguration.vue';
import GatewayPublicationLookup from '../components/GatewayPublicationLookup.vue';
import NativeAiRouteLookup from '../components/NativeAiRouteLookup.vue';
import WebsiteGovernance from '../components/WebsiteGovernance.vue';
const currentRoute=useRoute(),router=useRouter();
const validSections=['routes','sources','consumers','services','governance','website','capture','advanced'];
const section=ref('routes'),advanced=ref('');
const modelRoutes = computed(() => currentRoute.query.resource === 'ai-routes');
const routeProvider = computed(() => modelRoutes.value && typeof currentRoute.query.provider === 'string' ? currentRoute.query.provider : undefined);
watch(()=>[currentRoute.path,currentRoute.query.section,modelRoutes.value],()=>{
 const requested=String(currentRoute.query.section||'');
 const plugins=currentRoute.path.endsWith('/plugins');
 section.value=validSections.includes(requested)?requested:plugins?'advanced':'routes';
 advanced.value=plugins || section.value === 'advanced' && modelRoutes.value ? 'resources' : '';
},{immediate:true});
function selectSection(id:string){
 if(section.value===id){advanced.value='';return;}
 void router.push({path:currentRoute.path,query:id==='routes'?{}:{section:id}});
}
const ingressLookup=ref<{name:string;identity?:{gateway:string;namespace:string;kind:'Ingress';name:string;uid:string;resourceVersion:string}}>();
const routeType=ref('ALL');
const routeTypeLabels={HTTP:'HTTP 服务',MODEL:'模型服务',MCP:'MCP 工具'} as const;
const r=useRemote(async signal=>{
 const [inventory,sources]=await Promise.all([api('/platform/gateway/inventory',{signal}),api('/platform/gateway/directory/sources',{signal})]);
 return {...inventory,physicalRoutes:inventory.routes,sources:sources.items};
},{retainData:true,formatError:nativeErrorMessage});
// The advanced resource editors load their own data. Only the plugin route selector needs inventory.
const advancedRoutes=useRemote(async signal=>{
 const inventory=await api<{routes:any[]}>('/platform/gateway/inventory',{signal});
 return inventory.routes;
},{formatError:nativeErrorMessage});
const routeListing=useRemote(async signal=>{
 const type=routeType.value;
 const payload=await api('/platform/gateway/directory/routes'+(type==='ALL'?'':'?type='+encodeURIComponent(type)),{signal});
 const missing=Array.isArray(payload.unavailableTypes)?payload.unavailableTypes:[];
 return {items:(payload.items as any[]).filter(row=>type==='ALL'||row.type===type),
  unavailable:(Object.keys(routeTypeLabels) as Array<keyof typeof routeTypeLabels>).filter(key=>missing.includes(key)).map(key=>routeTypeLabels[key])};
},{formatError:nativeErrorMessage});
watch([section,routeType],()=>{if(section.value==='routes')routeListing.load()},{immediate:true});
function refresh(){r.load();if(section.value==='routes')routeListing.load()}
watch(section,(next)=>{if(next!=='advanced')void r.load()},{immediate:true});
watch([section,advanced],([next,panel])=>{
 if(next==='advanced'&&panel==='resources')void advancedRoutes.load();
},{immediate:true});
const sections=[{id:'routes',label:'接口与能力'},{id:'sources',label:'服务连接'},{id:'consumers',label:'访问凭据'},{id:'services',label:'服务节点'},{id:'governance',label:'共享治理'},{id:'website',label:'网页入口策略'},{id:'capture',label:'采集服务'},{id:'advanced',label:'高级管理'}];
</script>
<template><div class="head"><div><RouterLink class="small" to="/admin">平台管理</RouterLink><h1>服务与运行设置</h1><p class="muted">维护平台共享的接口入口、服务连接和运行策略。</p></div><button v-if="section!=='advanced'&&(section==='routes'||!r.error.value||r.data.value)" @click="refresh">刷新配置</button></div>
<nav class="tabs settings-sections" aria-label="服务与运行设置分类"><button v-for="s in sections" :key="s.id" :class="{active:section===s.id}" :aria-pressed="section===s.id" @click="selectSection(s.id)">{{s.label}}</button></nav>
<GatewayPublicationLookup v-if="section==='routes'" :ingress="ingressLookup"/>
<NativeAiRouteLookup v-if="section==='routes'"/>
<section v-if="section==='routes'" class="panel"><div class="head"><div><h2>接口与能力</h2><p class="small muted">资源名按网关原样展示。需要知道对应哪个市场能力时，请核对发布归属；未关联的原生路由请在原版 Higress 编辑。</p></div><RouterLink class="button" to="/manage">接入新能力</RouterLink></div><div class="toolbar"><label>接口类型 <select v-model="routeType" aria-label="接口类型"><option value="ALL">全部类型</option><option value="HTTP">HTTP服务</option><option value="MODEL">模型服务</option><option value="MCP">MCP工具</option></select></label><span class="small muted">共{{routeListing.data.value?.items.length ?? 0}}项</span></div><RemoteState :loading="routeListing.loading.value" :error="routeListing.error.value" @retry="routeListing.load"><template v-if="routeListing.data.value"><p v-if="routeListing.data.value.unavailable.length" class="notice warn" role="status">{{routeListing.data.value.unavailable.join("、")}}暂时无法读取；以下仅显示已读取的资源。</p><div class="table-wrap"><table><thead><tr><th>网关资源名</th><th>调用路径</th><th>目标服务</th><th>管理方式</th><th>操作</th></tr></thead><tbody><tr v-for="route in routeListing.data.value.items" :key="route.type+':'+(route.nativeKind||route.type)+':'+route.name"><td>{{route.name}}<small>{{route.type==='MODEL'?'模型服务':route.type==='MCP'?'MCP工具':'HTTP服务'}}</small></td><td><div v-for="p in route.paths" :key="p.host+p.path">{{p.host||'任意域名'}}<small>{{p.path}}</small></div></td><td>{{route.destination}}</td><td><span class="tag">{{route.ownershipState==='UNVERIFIED'?'归属待核实':route.managed?'走市场发布流程':'管理员维护'}}</span><small v-if="route.nativeKind">{{route.nativeKind==='Ingress'?'网关位置：路由管理':route.nativeKind==='AiRoute'?'网关位置：AI 路由':'网关位置：MCP 管理'}}</small></td><td><div class="actions"><button v-if="route.nativeIdentity" type="button" @click="ingressLookup={name:route.name,identity:route.nativeIdentity}">查看原生路由</button><button v-if="route.nativeKind==='Ingress'||!route.nativeKind&&route.type==='HTTP'" type="button" @click="ingressLookup={name:route.name}">核对市场归属</button><RouterLink v-if="route.ownershipState==='VERIFIED'&&publishedConfigurationLink(route)" :to="publishedConfigurationLink(route)!">管理配置</RouterLink><span v-else-if="route.managed||route.internal" class="small muted">只读运行配置</span><span v-else-if="route.legacyEditorAmbiguous" class="small muted">有同名市场接口，请在原版 Higress 编辑</span><span v-else-if="route.nativeIdentity" class="small muted">请在原版 Higress 编辑</span><GatewayRouteEditor v-else-if="route.type==='HTTP'" :name="route.name" @saved="refresh"/><GatewayBusinessRouteEditor v-else :name="route.name" :kind="route.kind" @saved="refresh"/></div></td></tr></tbody></table></div></template></RemoteState></section><p v-if="section==='capture'" class="capture-help muted">采集服务接收网关上报的调用记录，用于查看耗时、用量和错误。请求和响应正文是否采集，取决于各接口的采集设置。</p>
<p v-if="section==='capture'&&r.error.value&&!r.data.value" class="notice warn">目前无法查看采集设置。这不代表采集已停止。请先确认市场与网关的连接，再重新加载。</p>
<RemoteState v-if="section!=='routes'&&section!=='advanced'" :loading="r.loading.value&&!r.data.value" :error="r.data.value?'':r.error.value" @retry="r.load"><template v-if="r.data.value"><p v-if="r.error.value" class="notice warn">刷新失败，正在显示上次读取的配置。{{r.error.value}}</p><section v-if="section==='sources'" class="panel"><div class="head"><div><h2>共享服务连接</h2><p class="small muted">服务发现来源可被多个路由引用，修改前请核对影响。</p></div><GatewaySourceCreate @saved="r.load"/></div><div class="table-wrap"><table><thead><tr><th>连接名称</th><th>地址</th><th>发现方式</th><th>操作</th></tr></thead><tbody><tr v-for="source in r.data.value.sources" :key="source.name"><td>{{source.displayName||source.name}}<small v-if="source.displayName&&source.displayName!==source.name">{{source.name}}</small><small v-if="source.platformRuntime">平台运行连接</small><small v-else-if="source.builtIn">集群服务发现</small></td><td>{{source.domain||'自动发现'}}{{source.port?':'+source.port:''}}</td><td>{{source.type==='dns'?'域名解析':source.type==='static'?'固定地址':source.type}}</td><td><GatewaySourceEditor v-if="!source.builtIn&&source.editable!==false&&['dns','static'].includes(source.type)" :name="source.name" :display-name="source.displayName" :runtime="source.platformRuntime" @saved="r.load"/></td></tr></tbody></table></div></section><GatewayConsumers v-if="section==='consumers'"/><GatewayServices v-if="section==='services'"/><GatewayConfigurations v-if="section==='governance'" :key="String(currentRoute.query.range||'')" initial-kind="plugins" :initial-scope="String(currentRoute.query.range||'')" plugin-purpose="rules" :routes="r.data.value.physicalRoutes" @saved="r.load"/><WebsiteGovernance v-if="section==='website'" :routes="r.data.value.physicalRoutes"/><GatewayConfigurations v-if="section==='capture'" initial-kind="plugins" plugin-purpose="capture" :routes="[]" @saved="r.load"/></template></RemoteState>
<template v-if="section==='advanced'"><div v-if="!advanced" class="advanced-cards"><button class="advanced-card" @click="advanced='resources'"><strong>资源与扩展配置</strong><span>模型提供者、路由、MCP 和插件作用域。</span><small>维护跨能力共享的资源与连接设置。</small></button><button class="advanced-card" @click="advanced='system'"><strong>全局运行设置</strong><span>全局连接、请求限制、压缩与高级运行参数。</span><small>修改可能影响平台内全部能力。</small></button></div><template v-else><button class="advanced-back" @click="advanced=''">返回高级管理</button><GatewayConfigurations v-if="advanced==='resources'" :key="routeProvider ?? (modelRoutes ? 'ai-routes' : 'resources')"
 :routes="advancedRoutes.data.value ?? []" :initial-kind="modelRoutes ? 'ai-routes' : undefined"
 :initial-provider="routeProvider" />
 <p v-if="advanced==='resources'&&advancedRoutes.error.value" class="notice warn" role="status">
   暂时无法读取运行路由，不能按路由配置治理规则。仍可管理其他配置。
   <button type="button" @click="advancedRoutes.load">重新读取运行路由</button>
 </p>
 <GatewaySystemConfiguration v-if="advanced==='system'"/></template></template></template>
<style scoped>.head h1{margin-top:10px}.advanced-cards{display:grid;grid-template-columns:1fr 1fr;gap:20px}.advanced-card{text-align:left;display:flex;flex-direction:column;gap:14px;background:#fff;padding:28px;border:1px solid #e5ecef;border-radius:12px}.advanced-card strong{font-size:16px;color:#183243}.advanced-card span{font-size:13px;color:#586f7c;line-height:1.8}.advanced-card small{color:#087580;line-height:1.8}.advanced-card:hover{border-color:#87b8b6}.advanced-back{margin-bottom:20px}.actions{margin:0;gap:8px}td small{max-width:360px;overflow-wrap:anywhere}@media(max-width:760px){.advanced-cards{grid-template-columns:1fr}}

@media(max-width:760px){
  .settings-sections{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:6px 8px;overflow:visible;padding:0 0 8px}
  .settings-sections button{min-height:44px;white-space:normal;text-align:left;padding:8px 10px}
  .settings-sections button.active{background:var(--surface,#fff)}
}
.capture-help{max-width:65ch}
</style>
