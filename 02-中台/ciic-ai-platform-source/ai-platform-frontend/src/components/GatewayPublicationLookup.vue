<script setup lang="ts">
import { upstreamAuthLabel } from '../upstream-auth-copy';
import { onBeforeUnmount, reactive, ref, watch } from 'vue';
import { api, ApiError, nativeErrorMessage } from '../api';
import NativeHttpDraftImport from './NativeHttpDraftImport.vue';
const props=defineProps<{ ingress?: {name:string; identity?:IngressIdentity} }>();
const panel=ref<HTMLDetailsElement>();
const kind=ref('Ingress'),name=ref(''),routeName=ref(''),busy=ref(false),failure=ref('');
type Reference={kind:string;name:string;namespace:string;state:string;scope?:string;routeName?:string;capabilityId?:string;capabilityName?:string;interfaceId?:string;interfaceKey?:string;publishedPath?:string;activeRevisionNumber?:number;changedSections?:string[]};
type IngressIdentity={gateway:string;namespace:string;kind:'Ingress';name:string;uid:string;resourceVersion:string};
type IngressPath={host:string;path:string;pathType:string;kubernetesBackend:string};
type SearchResult={items:{identity:IngressIdentity;paths:IngressPath[]}[];matched:number};
type IngressPreview={identity:IngressIdentity;ingressClass:string;paths:IngressPath[];destination:string;defaultKubernetesBackend:string;rewrite:string;notices:string[];readOnly:true};
const result=ref<Reference>();
const ingressPreview=ref<IngressPreview>();
type DomainBinding={host:string;name:string;uid:string;resourceVersion:string;enableHttps:'off'|'on'|'force';certificateReference:string};
const domainBindings=ref<DomainBinding[]>(),domainBusy=ref(false),domainError=ref('');
const httpsModes={off:'仅 HTTP',on:'启用 HTTPS',force:'强制跳转 HTTPS'};
let domainRequest: AbortController | undefined;
function resetDomains(){
  domainRequest?.abort();domainRequest=undefined;
  domainBindings.value=undefined;domainBusy.value=false;domainError.value='';
}
async function checkDomains(){
  if(domainBusy.value||!ingressPreview.value)return;
  resetDomains();
  const {name,uid,resourceVersion,gateway,namespace}=ingressPreview.value.identity;
  const controller=new AbortController();domainRequest=controller;domainBusy.value=true;
  const query=new URLSearchParams({name,uid,resourceVersion});
  try{
    const found:{identity:IngressIdentity;domains:DomainBinding[]}=await api('/platform/gateway/directory/routes/ingress-domains?'+query,{signal:controller.signal});
    if(controller.signal.aborted)return;
    const identity=found.identity;
    if(!identity||identity.kind!=='Ingress'||identity.name!==name||identity.uid!==uid||identity.resourceVersion!==resourceVersion||identity.gateway!==gateway||identity.namespace!==namespace){
      domainError.value='域名核对结果不是当前选定的路由，请重新预览。';return;
    }
    domainBindings.value=found.domains;
  }catch(e){
    if(!controller.signal.aborted)domainError.value=e instanceof ApiError && e.code==='GATEWAY_INVENTORY_UNAVAILABLE'
      ? '暂时无法读取域名声明，请检查市场机器身份的读取权限或网关连接。' : nativeErrorMessage(e);
  }
  finally{if(domainRequest===controller){domainRequest=undefined;domainBusy.value=false;}}
}
type PluginRule={index:number;scopes:string[];declaredState:string;globalAuthentication:string;consumerList:string};
type NativePlugin={name:string;uid:string;resourceVersion:string;pluginName:string;pluginVersion:string;authentication:string;rules:PluginRule[]};
type NativeUpstream={destination:string;source:{name:string;type:string;bridgeName:string;bridgeUid:string;bridgeResourceVersion:string;entryVersion:string};registrations:{upstreamId:string;name:string;version:number;authMode:string;state:string}[]};
type DependencyKind='plugins'|'upstream';
const dependency=reactive({plugins:{busy:false,error:'',data:undefined as NativePlugin[]|undefined},
  upstream:{busy:false,error:'',data:undefined as NativeUpstream|undefined}});
const dependencyRequests:Partial<Record<DependencyKind,AbortController>>={};
function resetDependency(key:DependencyKind){
  dependencyRequests[key]?.abort();delete dependencyRequests[key];
  Object.assign(dependency[key],{busy:false,error:'',data:undefined});
}
function resetDependencies(){resetDomains();resetDependency('plugins');resetDependency('upstream');}
watch(ingressPreview,resetDependencies,{flush:'sync'});
async function checkDependency(key:DependencyKind){
  const selection=ingressPreview.value?.identity;
  if(!selection||dependency[key].busy)return;
  resetDependency(key);
  const controller=new AbortController();dependencyRequests[key]=controller;dependency[key].busy=true;
  const {name,uid,resourceVersion}=selection;
  try{
    const found=await api<{identity:IngressIdentity;readOnly:true;plugins?:NativePlugin[]} & Partial<NativeUpstream>>(
      '/platform/gateway/directory/routes/ingress-'+key+'?'+new URLSearchParams({name,uid,resourceVersion}),{signal:controller.signal});
    if(controller.signal.aborted)return;
    if(found.readOnly!==true||!found.identity||(['kind','name','uid','resourceVersion','namespace','gateway'] as const).some(k=>found.identity[k]!==selection[k]))
      throw new Error('核对结果不是当前选定的路由，请重新预览。');
    if(key==='plugins'&&Array.isArray(found.plugins))dependency.plugins.data=found.plugins;
    else if(key==='upstream'&&found.source&&Array.isArray(found.registrations)&&typeof found.destination==='string')
      dependency.upstream.data={source:found.source,registrations:found.registrations,destination:found.destination};
    else throw new Error('网关依赖核对结果不完整，请重试。');
  }catch(e){if(!controller.signal.aborted)dependency[key].error=e instanceof ApiError&&e.code==='GATEWAY_INVENTORY_UNAVAILABLE'
    ?'无法核对这项网关依赖，请检查市场机器身份的读取权限或网关连接。':nativeErrorMessage(e);}
  finally{if(dependencyRequests[key]===controller){delete dependencyRequests[key];dependency[key].busy=false;}}
}
const scopeLabels:Record<string,string>={GLOBAL:'全局默认',ROUTE:'路由',DOMAIN:'域名',SERVICE:'服务',ROUTE_UNVERIFIED:'路由匹配未确认',
  DOMAIN_UNVERIFIED:'域名匹配未确认',SERVICE_UNVERIFIED:'服务匹配未确认',MATCH_UNVERIFIED:'组合或未知作用域，未确认是否生效'};
const declarationLabels:Record<string,string>={DISABLED:'声明禁用',ENABLED:'声明启用',UNDECLARED:'未显式声明',UNVERIFIED:'无法核对'};
const allowLabels:Record<string,string>={EMPTY:'声明为空',PRESENT:'已声明',UNDECLARED:'未声明',UNVERIFIED:'无法核对'};
const upstreamLabels:Record<string,string>={MATCHED:'来源与登记版本一致',UNVERIFIED:'原生来源关联尚未核实',RECREATED:'同名来源对象已重建',
  TARGET_CHANGED:'登记指向其他网关或作用域',CHANGED:'原生来源版本已变更',ENDPOINT_MISMATCH:'登记的地址、端口或协议不一致',KEY_CHANGE_IN_PROGRESS:'上游密钥变更中'};
const statuses:Record<string,string>={IN_SYNC:'运行配置与市场记录一致',NATIVE_OVERRIDE:'市场发布已应用，仍保留网关侧调整',CHANGED:'已在网关修改',REPLACED:'网关有同名新资源，不是原来发布的对象',MISSING:'网关资源已不存在',UNLINKED:'没有可确认的市场发布记录',AMBIGUOUS:'存在多条记录，无法确认对应关系',PUBLISHING:'市场操作进行中，请稍后重新核对',SCOPE_REQUIRED:'共享认证不能只按插件名查询，请输入网关路由名',SCOPE_AMBIGUOUS:'规则包含其他路由或作用域，不能只归到这条路由',SCOPE_ROUTE_MISSING:'对应网关路由已不存在',SCOPE_ROUTE_REPLACED:'存在同名新路由，不是市场发布的原路由'};
// Only send routeName when the server has confirmed scoped lookup support for this resource.
const routeScoped=ref(false);
let pending: AbortController | undefined;
let searchRequest: AbortController | undefined;
const searchTerm=ref(''),searching=ref(false),searchError=ref('');
const searchResult=ref<SearchResult>();
const selected=ref<IngressIdentity>();
function resetSearch(){
  searchRequest?.abort();searchRequest=undefined;
  searching.value=false;searchError.value='';searchResult.value=undefined;
}
watch(searchTerm,resetSearch,{flush:'sync'});
async function searchIngress(){
  resetSearch();
  const controller=new AbortController();
  searchRequest=controller;searching.value=true;
  const query=new URLSearchParams({q:searchTerm.value.trim()});
  try{
    const rows:SearchResult=await api('/platform/gateway/directory/routes/ingress-search?'+query,{signal:controller.signal});
    if(!controller.signal.aborted)searchResult.value=rows;
  }catch(e){if(!controller.signal.aborted)searchError.value=nativeErrorMessage(e);}
  finally{if(searchRequest===controller){searchRequest=undefined;searching.value=false;}}
}
function openNativeResult(identity:IngressIdentity){
  kind.value='Ingress';name.value=identity.name;reset();
  selected.value=identity;
  void previewNativeIngress();
}
function reset() {
  resetDomains();
  pending?.abort();
  pending=undefined;
  busy.value=false;
  result.value=undefined;
  ingressPreview.value=undefined;
  failure.value='';
}
watch([kind,name],()=>{
  selected.value=undefined;
  reset();
  routeScoped.value=false;
  routeName.value='';
},{flush:'sync'});
watch(routeName, reset, {flush:'sync'});
watch(()=>props.ingress, selection=>{
  if(!selection)return;
  kind.value='Ingress';
  name.value=selection.name;
  selected.value=undefined;reset();
  if(panel.value){
    panel.value.open=true;
    panel.value.querySelector('summary')?.focus();
  }
  if(selection.identity){selected.value=selection.identity;void previewNativeIngress();}
  else void lookup();
},{flush:'post'});
onBeforeUnmount(()=>{reset();resetSearch();resetDependencies();});
async function lookup(){
  if(!name.value.trim()||busy.value||(routeScoped.value&&!routeName.value.trim()))return;
  const controller=new AbortController();
  pending=controller;
  busy.value=true;failure.value='';result.value=undefined;
  ingressPreview.value=undefined;resetDomains();
  const query=new URLSearchParams({kind:kind.value,name:name.value.trim()});
  if(routeScoped.value&&routeName.value.trim())query.set('routeName',routeName.value.trim());
  try{
    const found:Reference=await api('/platform/gateway/publication-reference?'+query,{signal:controller.signal});
    if(!controller.signal.aborted){routeScoped.value=found.scope==='INGRESS_RULES';result.value=found;}
  }catch(e){if(!controller.signal.aborted)failure.value=nativeErrorMessage(e);}
  finally{if(pending===controller){pending=undefined;busy.value=false;}}
}
async function previewNativeIngress(){
  if(kind.value!=='Ingress'||!name.value.trim()||busy.value)return;
  const controller=new AbortController();
  pending=controller;
  busy.value=true;failure.value='';result.value=undefined;ingressPreview.value=undefined;resetDomains();
  const query=new URLSearchParams({name:name.value.trim()});
  if(selected.value){query.set('uid',selected.value.uid);query.set('resourceVersion',selected.value.resourceVersion);}
  try{
    const found:IngressPreview=await api('/platform/gateway/directory/routes/ingress-preview?'+query,{signal:controller.signal});
    if(!controller.signal.aborted)ingressPreview.value=found;
  }catch(e){if(!controller.signal.aborted)failure.value=nativeErrorMessage(e);}
  finally{if(pending===controller){pending=undefined;busy.value=false;}}
}
</script>

<template>
  <details ref="panel" class="panel">
    <summary>预览原生路由与核对市场归属</summary>
    <p class="small muted">可按调用路径查找普通路由，也可以输入 Higress 里的原生资源名。查找和预览不依赖下方的合并目录，不写网关，也不自动关联市场记录。已登记的共享 Key 认证需按指定路由核对。</p>
    <form class="toolbar" @submit.prevent="searchIngress">
      <label>查找普通路由 <input v-model="searchTerm" maxlength="253" placeholder="调用路径、域名或原生名称"/></label>
      <button type="submit" :disabled="searching">{{searching?'正在读取…':'按路径或名称查找'}}</button>
    </form>
    <p v-if="searchError" class="error" role="alert">{{searchError}}</p>
    <div v-if="searchResult" class="small" aria-live="polite">
      <p v-if="!searchResult.matched" class="muted">没有匹配的普通路由。</p>
      <template v-else>
        <p class="muted">匹配 {{searchResult.matched}} 条<span v-if="searchResult.matched>searchResult.items.length">，只展示前 {{searchResult.items.length}} 条，请缩小搜索范围</span>。</p>
        <ul>
          <li v-for="row in searchResult.items" :key="row.identity.uid">
            <button type="button" @click="openNativeResult(row.identity)">预览 {{row.identity.name}}</button>
            <span v-if="row.paths.length"> · {{row.paths.map(path=>[path.host,path.path].filter(Boolean).join(' ')).filter(Boolean).join('、')}}</span>
          </li>
        </ul>
      </template>
    </div>
    <form class="toolbar" @submit.prevent="lookup">
      <label>资源类型 <select v-model="kind" :disabled="busy"><option value="Ingress">路由（Ingress）</option><option value="WasmPlugin">插件（WasmPlugin）</option></select></label>
      <label>原生资源名 <input v-model="name" required maxlength="253" :disabled="busy" placeholder="复制原生资源名"/></label>
      <label v-if="routeScoped">网关路由名 <input v-model="routeName" required maxlength="253" :disabled="busy" placeholder="填共享认证规则里的原生路由名"/></label>
      <button type="submit" :disabled="busy">{{busy?'核对中…':'查找市场记录'}}</button>
      <button v-if="kind==='Ingress'" type="button" :disabled="busy||!name.trim()" @click="previewNativeIngress">预览原生路由</button>
    </form>
    <p v-if="failure" class="error" role="alert">{{failure}}</p>
    <div v-if="ingressPreview" class="notice" aria-live="polite">
      <div><strong>{{ingressPreview.identity.name}}</strong> · 原生路由只读预览</div>
      <p class="small muted">网关：{{ingressPreview.identity.gateway}} · 命名空间：{{ingressPreview.identity.namespace}} · 网关类：{{ingressPreview.ingressClass||'未声明'}}</p>
      <ul v-if="ingressPreview.paths.length">
        <li v-for="(path,index) in ingressPreview.paths" :key="index">{{path.host||'任意域名'}} · {{path.path||'未声明路径'}} · {{path.pathType==='Exact'?'精确匹配':path.pathType==='Prefix'?'前缀匹配':path.pathType||'规则未声明'}}<span v-if="path.kubernetesBackend"> · Kubernetes 服务：{{path.kubernetesBackend}}</span></li>
      </ul>
      <p v-if="ingressPreview.destination">Higress 转发目标：{{ingressPreview.destination}}</p>
      <p v-if="ingressPreview.defaultKubernetesBackend">Kubernetes 默认服务：{{ingressPreview.defaultKubernetesBackend}}</p>
      <p v-if="ingressPreview.rewrite">转发路径：{{ingressPreview.rewrite}}</p>
      <button type="button" :disabled="domainBusy" @click="checkDomains">{{domainBusy?'正在核对…':'核对域名与 HTTPS'}}</button>
      <p v-if="domainError" class="error" role="alert">{{domainError}}</p>
      <div v-if="domainBindings" class="small" aria-live="polite">
        <p>域名声明与路由引用一致（未检查证书内容或实际连接）。</p>
        <ul><li v-for="domain in domainBindings" :key="domain.uid">
          <strong>{{domain.host}}</strong> · {{httpsModes[domain.enableHttps]}}<span v-if="domain.certificateReference"> · 证书引用：{{domain.certificateReference}}</span>
          <div class="muted">ConfigMap：{{domain.name}} · UID：{{domain.uid}} · 资源版本：{{domain.resourceVersion}}</div>
        </li></ul>
      </div>
      <div class="toolbar">
        <button type="button" :disabled="dependency.plugins.busy" @click="checkDependency('plugins')">{{dependency.plugins.busy?'正在核对插件…':'核对插件与鉴权'}}</button>
        <button type="button" :disabled="dependency.upstream.busy" @click="checkDependency('upstream')">{{dependency.upstream.busy?'正在核对上游…':'核对已登记上游'}}</button>
      </div>
      <p v-if="dependency.plugins.error" class="error" role="alert">{{dependency.plugins.error}}</p>
      <div v-if="dependency.plugins.data" class="small" aria-live="polite">
        <p>以下为本网关命名空间的插件声明，不判定规则优先级或实际鉴权结果，也不显示消费者名单或凭据。</p>
        <p v-if="!dependency.plugins.data.length">未找到可展示的插件规则；这不表示路由无需鉴权。</p>
        <ul v-else>
          <li v-for="plugin in dependency.plugins.data" :key="plugin.uid">
            <strong>{{plugin.pluginName||plugin.name}}</strong><span v-if="plugin.pluginVersion"> {{plugin.pluginVersion}}</span>
            <span v-if="plugin.authentication==='CONSOLE_KEY_AUTH'"> · Key 认证</span><span v-else-if="plugin.authentication==='AUTH_PLUGIN'"> · 鉴权相关插件</span>
            <div class="muted">原生插件：{{plugin.name}} · UID：{{plugin.uid}} · 资源版本：{{plugin.resourceVersion}}</div>
            <ul><li v-for="rule in plugin.rules" :key="rule.index">
              <span v-if="rule.index">规则 {{rule.index}} · </span>{{rule.scopes.map(s=>scopeLabels[s]||'未知作用域').join('、')}} · {{declarationLabels[rule.declaredState]}}
              <span v-if="plugin.authentication==='CONSOLE_KEY_AUTH'&&rule.index===0"> · 全局认证开关：{{declarationLabels[rule.globalAuthentication]}}</span>
              <span v-if="plugin.authentication==='CONSOLE_KEY_AUTH'&&rule.index!==0"> · 消费者名单：{{allowLabels[rule.consumerList]}}（不显示名单）</span>
            </li></ul>
          </li>
        </ul>
      </div>
      <p v-if="dependency.upstream.error" class="error" role="alert">{{dependency.upstream.error}}</p>
      <div v-if="dependency.upstream.data" class="small" aria-live="polite">
        <p>Higress 转发目标：<strong>{{dependency.upstream.data.destination}}</strong> · 原生服务来源：{{dependency.upstream.data.source.name}}（{{dependency.upstream.data.source.type==='dns'?'DNS':'静态地址'}}）</p>
        <p v-if="!dependency.upstream.data.registrations.length">没有找到这个来源的市场上游登记，不按同名选择或创建上游。</p>
        <ul v-else><li v-for="item in dependency.upstream.data.registrations" :key="item.upstreamId">
          市场上游：<strong>{{item.name}}</strong> · 版本 {{item.version}} · {{upstreamLabels[item.state]||'状态未确认'}} · {{upstreamAuthLabel(item.authMode)}}
        </li></ul>
        <p class="muted">这只是来源核对，不检查真实转发、不读取密钥、不创建关联。</p>
        <NativeHttpDraftImport :identity="ingressPreview.identity" :registrations="dependency.upstream.data.registrations" />
        <details><summary>原生服务来源身份</summary><p class="muted">McpBridge：{{dependency.upstream.data.source.bridgeName}} · UID：{{dependency.upstream.data.source.bridgeUid}} · 资源版本：{{dependency.upstream.data.source.bridgeResourceVersion}} · 来源版本：{{dependency.upstream.data.source.entryVersion}}</p></details>
      </div>
      <ul class="small muted"><li v-for="notice in ingressPreview.notices" :key="notice">{{notice}}</li></ul>
      <details><summary>原生资源身份</summary><p class="small muted">类型：{{ingressPreview.identity.kind}} · UID：{{ingressPreview.identity.uid}} · 资源版本：{{ingressPreview.identity.resourceVersion}}</p></details>
    </div>
    <div v-if="result" class="notice" aria-live="polite">
      <div><strong>{{result.name}}</strong> · {{result.scope==='INGRESS_RULES'&&result.state==='IN_SYNC'?'该路由的认证规则与发布记录一致':statuses[result.state]||result.state}}<span v-if="result.changedSections?.length"> · 差异范围：{{result.changedSections.join('、')}}</span></div>
      <p class="small muted">网关命名空间：{{result.namespace}}</p>
      <p v-if="result.scope==='INGRESS_RULES'&&result.routeName" class="small muted">仅核对 {{result.routeName}} 的独立匹配规则，不代表整个插件配置或实际鉴权结果一致。</p>
      <template v-if="result.capabilityId">
        <RouterLink :to="{path:`/manage/${encodeURIComponent(result.capabilityId)}`,query:result.interfaceId?{interface:result.interfaceId}:{}}">{{result.state==='MISSING'?'原市场记录':'市场能力'}}：{{result.capabilityName}}</RouterLink>
        <span v-if="result.activeRevisionNumber!=null"> · 市场生效版本 #{{result.activeRevisionNumber}}</span>
        <div v-if="result.interfaceKey">接口：{{result.interfaceKey}} · {{result.publishedPath}}</div>
      </template>
    </div>
  </details>
</template>
