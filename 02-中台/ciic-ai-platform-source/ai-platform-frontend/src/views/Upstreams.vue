<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { api, command, errorMessage, gatewayEditingAvailable } from '../api';
import { useRemote } from '../useRemote';
import { refreshOnReturn } from '../refresh-on-return';
import { upstreamAuthModes, upstreamAuthLabel } from '../upstream-auth-copy';
import { notify } from '../state';
import GatewaySourceCreate from '../components/GatewaySourceCreate.vue';
import MarketModelServiceForm from '../components/MarketModelServiceForm.vue';
import UpstreamConnectionActions from '../components/UpstreamConnectionActions.vue';
import RemoteState from '../components/RemoteState.vue';
import Modal from '../components/Modal.vue';

type Service = {
 upstreamId:string; name:string; kind:'MODEL'|'SERVICE'; host:string; port:number; scheme:string;
 version:number; versionNumber:number; authMode:string; archived?:boolean; hasCredential?:boolean;
 serviceKeyState?:string; serviceKeyIssue?:string; connectionState:string; associationState?:string;
 activeReferenceCount:number; aiProvider?:string; aiAddressMode?:'BASE_URL'|'ENDPOINT'; aiAddressPath?:string;
 sourceName?:string; discoveredServiceName?:string;
};
type DirectorySource = {name:string; displayName?:string; domain?:string; version?:string; type:string;
 canRegisterForCapability?:boolean; requiresDiscoveredService?:boolean};
type Discovered = {name:string; port:number; protocol:string};
const group=ref<'SERVICE'|'MODEL'|'ARCHIVED'>('MODEL');
const name=ref(''),term=ref(''),cursor=ref(''),previous=ref<string[]>([]);
const rows=useRemote(signal=>{
 const q=new URLSearchParams({limit:'20',state:group.value==='ARCHIVED'?'ARCHIVED':'CURRENT'});
 if(group.value!=='ARCHIVED')q.set('kind',group.value);
 if(term.value)q.set('q',term.value);
 if(cursor.value)q.set('cursor',cursor.value);
 return api<{items:Service[]; nextCursor?:string; hasMore:boolean}>('/upstreams/manage?'+q,{signal});
});
const stateLabels:Record<string,string>={CONNECTED:'已接入',UNCONNECTED:'未关联原生资源',MISSING:'失联',NEEDS_REVIEW:'待核对',UNKNOWN:'无法核对',ARCHIVED:'已归档'};
const associationLabels:Record<string,string>={UNVERIFIED:'旧接入尚未核对原生身份',TARGET_CHANGED:'关联的网关实例已变化',RECREATED:'原生资源已重建',MISSING:'网关找不到此服务',NOT_VISIBLE:'原生来源不可见',CHANGED:'原生服务配置已变化'};
const address=(s:Service)=>`${s.scheme.toLowerCase()}://${s.host}:${s.port}${s.aiAddressPath||''}`;
const managed=ref<Service>();
const detail=useRemote(signal=>api<{activeReferenceCount:number;manageableReferences:{capabilityId:string;name:string}[];truncated:boolean}>('/upstreams/'+managed.value?.upstreamId+'/impact',{signal}));
const versions=useRemote(signal=>api<{items:Service[]}>('/upstreams/'+managed.value?.upstreamId+'/versions',{signal}));
const sourceCreate=ref<{open(source?:Service):void}>(),model=ref<Service|true>();
const canCreateSource=ref(false),canCreateModel=ref(false);
const attach=ref(false),sourceName=ref(''),targetKey=ref(''),discovered=ref<Discovered[]>([]);
const busy=ref(false),reading=ref(false),error=ref(''),form=ref({name:'',authMode:'GATEWAY_ONLY',credential:''});
const directory=useRemote(signal=>api<{items:DirectorySource[];canDiscoverClusterServices:boolean}>('/platform/gateway/directory/sources?view=business',{signal}));
const candidates=computed(()=>directory.data.value?.items.filter(x=>x.canRegisterForCapability&&x.type!=='unresolved')||[]);
const source=computed(()=>candidates.value.find(x=>x.name===sourceName.value));
const useDiscovery=computed(()=>sourceName.value==='@cluster'||source.value?.requiresDiscoveredService);
const key=(item:Discovered)=>item.name+':'+item.port;
const target=computed(()=>discovered.value.find(item=>key(item)===targetKey.value));
let detach=()=>{};
onMounted(()=>{
 void rows.load();
 void gatewayEditingAvailable('source').then(value=>canCreateSource.value=value);
 void gatewayEditingAvailable().then(value=>canCreateModel.value=value);
 detach=refreshOnReturn(document,window,rows.load,()=>!rows.loading.value&&!document.querySelector('[role="dialog"]'));
});
onUnmounted(()=>detach());
function navigate(next=group.value){group.value=next;term.value=name.value.trim();previous.value=[];cursor.value='';void rows.load();}
function nextPage(){if(rows.data.value?.nextCursor){previous.value.push(cursor.value);cursor.value=rows.data.value.nextCursor;void rows.load();}}
function previousPage(){cursor.value=previous.value.pop()||'';void rows.load();}
function show(s:Service){managed.value=s;void detail.load();void versions.load();}
function saved(kind:'SERVICE'|'MODEL'){model.value=undefined;managed.value=undefined;name.value='';navigate(kind);notify('上游服务已保存，可在能力接口中选用。');}
function openAttachment(){attach.value=true;sourceName.value='';targetKey.value='';error.value='';form.value={name:'',authMode:'GATEWAY_ONLY',credential:''};void directory.load();}
async function selectSource(){
 const selected=sourceName.value;
 targetKey.value='';error.value='';discovered.value=[];reading.value=Boolean(useDiscovery.value);
 if(!form.value.name&&!useDiscovery.value&&source.value)form.value.name=source.value.displayName||source.value.name;
 if(!useDiscovery.value)return;
 try{const values=await api<Discovered[]>('/platform/gateway/directory/discovered-services'+(selected==='@cluster'?'':'?source='+encodeURIComponent(selected)));
  if(sourceName.value===selected)discovered.value=values;
 }catch(e){if(sourceName.value===selected)error.value=errorMessage(e)}finally{if(sourceName.value===selected)reading.value=false;}
}
async function register(){
 if(busy.value||(!source.value&&!useDiscovery.value)||(useDiscovery.value&&!target.value))return;
 busy.value=true;error.value='';
 try{
  const data={name:form.value.name.trim(),authMode:form.value.authMode,credential:form.value.authMode==='FIXED_UPSTREAM_CREDENTIAL'?form.value.credential.trim():null,sourceVersion:source.value?.version};
  if(useDiscovery.value&&target.value)await command('/platform/gateway/directory/discovered-services/registration',{...data,source:source.value?.name??null,service:target.value.name,port:target.value.port});
  else await command('/platform/gateway/directory/sources/'+encodeURIComponent(sourceName.value)+'/registration',data);
  form.value.credential='';attach.value=false;saved('SERVICE');
 }catch(e){error.value=errorMessage(e)}finally{busy.value=false}
}
</script>

<template>
 <div class="head"><div><h1>上游服务管理</h1><p class="muted">在这里登记能力调用的后端服务。所有调用都先经过 Higress 鉴权。</p></div>
  <div class="actions">
   <button type="button" @click="openAttachment">接入已有业务服务</button>
   <button v-if="canCreateSource" type="button" @click="sourceCreate?.open()">新增业务服务</button>
   <button v-if="canCreateModel" class="primary" type="button" @click="model=true">新增模型服务</button>
  </div>
 </div>
 <nav class="tabs" aria-label="服务分类">
  <button v-for="item in [{key:'MODEL',label:'模型服务'},{key:'SERVICE',label:'业务与工具服务'},{key:'ARCHIVED',label:'已归档'}] as const" :key="item.key" :aria-pressed="group===item.key" :class="{active:group===item.key}" @click="navigate(item.key)">{{item.label}}</button>
 </nav>
 <form class="toolbar" @submit.prevent="navigate()">
  <input v-model="name" maxlength="100" aria-label="搜索上游服务" placeholder="搜索服务名称或主机"><button>搜索</button>
 </form>
 <RemoteState :loading="rows.loading.value" :error="rows.error.value" :empty="rows.data.value?.items.length===0" @retry="rows.load">
  <section class="panel table-wrap"><table>
   <thead><tr><th>服务名称</th><th>服务地址</th><th>上游鉴权</th><th>接入状态</th><th>在线能力</th><th>操作</th></tr></thead>
   <tbody><tr v-for="s in rows.data.value?.items" :key="s.upstreamId">
    <td><strong>{{s.name}}</strong><small v-if="group==='ARCHIVED'">{{s.kind==='MODEL'?'模型服务':'业务与工具服务'}}</small></td>
    <td class="address">{{address(s)}}</td><td>{{upstreamAuthLabel(s.authMode)}}</td>
    <td>{{stateLabels[s.connectionState]||'待核对'}}</td><td>{{s.activeReferenceCount}} 个</td>
    <td><button type="button" @click="show(s)">查看详情</button></td>
   </tr></tbody>
  </table></section>
 </RemoteState>
 <div v-if="previous.length||rows.data.value?.hasMore" class="toolbar pagination">
  <button :disabled="!previous.length||rows.loading.value" @click="previousPage">上一页</button><span>第 {{previous.length+1}} 页</span>
  <button :disabled="!rows.data.value?.hasMore||rows.loading.value" @click="nextPage">下一页</button>
 </div>
 <GatewaySourceCreate ref="sourceCreate" controlled with-access @saved="saved('SERVICE')"/>
 <MarketModelServiceForm v-if="model" :initial="model===true?undefined:{name:model.name,url:address(model),authMode:model.authMode,addressMode:model.aiAddressMode}" @close="model=undefined" @saved="saved('MODEL')"/>
 <Modal v-if="managed&&!model" :title="managed.name" @close="managed=undefined">
  <dl class="details"><dt>服务地址</dt><dd>{{address(managed)}}</dd><dt>上游鉴权</dt><dd>{{upstreamAuthLabel(managed.authMode)}}</dd>
   <dt>接入状态</dt><dd>{{stateLabels[managed.connectionState]}} <small v-if="managed.associationState">{{associationLabels[managed.associationState]}}</small></dd>
   <dt>在线能力</dt><dd>{{managed.activeReferenceCount}} 个</dd>
  </dl>
  <p v-if="detail.error.value" class="error" role="alert">{{detail.error.value}}</p>
  <ul v-if="detail.data.value?.manageableReferences.length"><li v-for="r in detail.data.value.manageableReferences" :key="r.capabilityId"><RouterLink :to="'/manage/'+r.capabilityId">{{r.name}}</RouterLink></li></ul>
  <details><summary>网关关联与版本</summary>
   <dl class="details"><dt>接入版本</dt><dd>v{{managed.versionNumber}}</dd>
    <dt>Higress {{managed.kind==='MODEL'?'AI 服务提供者':'服务来源'}}</dt><dd>{{managed.aiProvider||managed.sourceName||'尚未关联'}}</dd>
    <template v-if="managed.discoveredServiceName"><dt>发现的服务</dt><dd>{{managed.discoveredServiceName}}</dd></template>
   </dl>
   <p v-if="versions.error.value" class="error">{{versions.error.value}}</p>
   <ul v-if="(versions.data.value?.items.length||0)>1"><li v-for="v in versions.data.value?.items" :key="v.upstreamId">v{{v.versionNumber}} · {{v.name}} · {{v.host}}:{{v.port}}</li></ul>
  </details>
  <p v-if="!managed.archived" class="muted">如需更改地址或鉴权方式，可复制配置重新接入，再在能力中选择新服务。现有调用不会自动切换。</p>
  <div class="actions">
   <button v-if="!managed.archived&&managed.kind==='MODEL'&&canCreateModel" @click="model=managed">复制接入</button>
   <button v-if="!managed.archived&&managed.kind==='SERVICE'&&canCreateSource" @click="sourceCreate?.open(managed);managed=undefined">复制接入</button>
   <UpstreamConnectionActions :upstream="managed" @saved="managed=undefined;rows.load()"/>
  </div>
 </Modal>
 <Modal v-if="attach" title="接入已有业务服务" @close="!busy&&(attach=false,form.credential='')">
  <form @submit.prevent="register">
   <p class="muted">选择网关中现有的具体服务。注册中心和证书由超级管理员在 Higress 维护。</p>
   <RemoteState :loading="directory.loading.value" :error="directory.error.value" @retry="directory.load">
    <label class="field">已有服务<select v-model="sourceName" required @change="selectSource">
     <option value="">请选择</option><option v-if="directory.data.value?.canDiscoverClusterServices" value="@cluster">集群内的业务服务</option>
     <option v-for="s in candidates" :key="s.name" :value="s.name">{{s.displayName||s.domain||s.name}}</option>
    </select></label>
    <label v-if="useDiscovery" class="field">服务及端口<select v-model="targetKey" required :disabled="reading" @change="!form.name&&target&&(form.name=target.name.split('.')[0])">
     <option value="">{{reading?'读取中…':discovered.length?'请选择':'没有可接入的服务'}}</option><option v-for="entry in discovered" :key="key(entry)" :value="key(entry)">{{key(entry)}} · {{entry.protocol}}</option>
    </select></label>
    <label class="field">服务名称<input v-model="form.name" required maxlength="100"></label>
    <label class="field">上游鉴权<select v-model="form.authMode" @change="form.credential=''"><option v-for="m in upstreamAuthModes" :key="m.value" :value="m.value">{{m.label}}</option></select><small>{{upstreamAuthModes.find(m=>m.value===form.authMode)?.help}}</small></label>
    <label v-if="form.authMode==='FIXED_UPSTREAM_CREDENTIAL'" class="field">固定上游凭据<input v-model="form.credential" type="password" required maxlength="4096" autocomplete="new-password" placeholder="如 Bearer …"></label>
   </RemoteState>
   <p v-if="error" class="error" role="alert">{{error}}</p>
   <button class="primary" :disabled="busy||reading||!sourceName||(useDiscovery&&!target)">{{busy?'正在保存…':'确认接入'}}</button>
  </form>
 </Modal>
</template>

<style scoped>
.address,dd { overflow-wrap:anywhere; }
.address { max-width:360px; }
small { display:block; color:var(--muted); }
.details { display:grid; grid-template-columns:max-content minmax(0,1fr); gap:8px 16px; }
dd { margin:0; }
.details dt { color:var(--muted); }
td:last-child { white-space:nowrap; }
.pagination { justify-content:flex-end; }
</style>
