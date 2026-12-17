<script setup lang="ts">
import { publishedConfigurationLink } from '../published-configuration';
import {computed,onBeforeUnmount,onMounted,ref,useId} from 'vue';
import {ApiError,api,nativeErrorMessage,query} from '../api';import {notify} from '../state';import Modal from './Modal.vue';import PluginSettingsEditor from './PluginSettingsEditor.vue';import NativePluginFields from './NativePluginFields.vue';import RemoteState from './RemoteState.vue';import ResourceConfigurationFields from './ResourceConfigurationFields.vue';
import NativeRequestBlocking from './NativeRequestBlocking.vue';
import NativeIpRestriction from './NativeIpRestriction.vue';
import NativeCorsPolicy from './NativeCorsPolicy.vue';
import PolicyNavigator from './PolicyNavigator.vue';
import SharedGovernanceCreate from './SharedGovernanceCreate.vue';
import AiRouteFields from './AiRouteFields.vue';
import AccessPolicyFields from './AccessPolicyFields.vue';
import type { FormSchema } from '../plugin-form';
import {followOperation,operationTerminal,type Operation} from '../operation-tracking';
import { installedPolicyPresentation, policyPresentation, type PolicyMenuItem } from '../policyNavigation';
const props=defineProps<{routes:any[],initialKind?:string,initialProvider?:string,initialTarget?:string,initialScope?:string,capabilityType?:string,pluginPurpose?:'rules'|'capture',
  capabilityPlugins?:{capability:string;iface?:string;matchSummary?:string;mappingSummary?:string;busy:boolean;
    draftFields?:Record<string,{configured:boolean}>}}>(),
  emit=defineEmits<{saved:[];editPolicy:[row:{name:string;policyField:string;title:string}]}>();
const kinds=[{value:'ai-providers',label:'模型提供者'},{value:'ai-routes',label:'模型路由'},{value:'mcp-servers',label:'MCP服务'},{value:'plugins',label:'治理插件'},{value:'routes',label:'接口入口'}];
const parsedDraft=computed({get(){try{return JSON.parse(draft.value)}catch{return {}}},set(value:any){draft.value=JSON.stringify(value,null,2)}});
const resourceFields=ref<{validate:()=>void}>(),pluginFields=ref<{validate:()=>void}>(),nativeFields=ref<{validate:()=>void}>();const createName=ref(''),providerKey=ref(''),confirmDelete=ref<any>();const domains=ref<any[]>([]);const kind=ref(props.initialKind||'ai-providers'),scope=ref(props.initialTarget?'ROUTE':'GLOBAL'),target=ref(props.initialTarget||''),search=ref(''),items=ref<any[]>([]),loading=ref(false),error=ref(''),selected=ref<any>(),draft=ref(''),saving=ref(false),attempt=ref(''),operation=ref<Operation>();
const tracking=ref(false),lookupFailed=ref(false),writeUncertain=ref(false),refreshingEditor=ref(false),editorError=ref('');
const editorLocked=computed(()=>saving.value||Boolean(operation.value)||writeUncertain.value||refreshingEditor.value);
const message=computed(()=>{
 const action=selected.value?.removed?'删除':'保存';
 if(writeUncertain.value)return `暂时无法确认是否已${action}。请先核对当前配置，不要重复提交。`;
 const state=operation.value?.state;
 if(!state)return '';
 if(state==='SUCCEEDED')return `配置已${action}。`;
 if(state==='CANCELLED')return `${action}已取消。请核对最新配置后再操作。`;
 if(state==='BLOCKED')return `${action}被阻止。请核对最新配置和所选范围后再操作。`;
 if(state==='FAILED')return `${action}未完成。请先核对最新配置再决定是否重试。`;
 if(lookupFailed.value)return `暂时查不到${action}结果。请先查询结果，不要重复提交。`;
 if(state==='RETRY_WAIT')return `系统将自动重试${action}，无需重复提交。`;
 return `正在${action}配置，结果会自动更新。`;
});
const dedicatedRouteRules = [
 { key:'request-block', title:'请求屏蔽', task:'按 URL、请求头或正文的特征拒绝调用。' },
 { key:'ip-restriction', title:'IP 访问控制' },
 { key:'cors', title:'浏览器跨域访问' },
];
const dedicatedRuleKeys = new Set(dedicatedRouteRules.map(rule=>rule.key));
const dedicatedEditors = {
 'request-block':NativeRequestBlocking, 'ip-restriction':NativeIpRestriction, cors:NativeCorsPolicy,
} as const;
const routeRuleTitles: Record<string,string> = {
 'ai-statistics':'模型用量统计', 'geo-ip':'客户端 IP 识别', 'log-request-response':'访问日志采样',
 'request-block':'请求屏蔽', 'ip-restriction':'IP 访问控制', cors:'浏览器跨域访问',
 'key-auth.internal':'应用访问授权', 'key-auth':'应用访问授权',
};
const aiRouteFields=ref<{validate:()=>void}>();
const configurationFormId=useId();
const savedAiRoute=ref(false);
const routeProviders=ref<{name:string,managed:boolean}[]>([]);
const linkedAiRouteCreation=computed(()=>kind.value==='ai-routes'&&selected.value?.creation&&Boolean(props.initialProvider));
const fixedTarget=computed(()=>Boolean(props.capabilityPlugins||props.initialTarget&&props.pluginPurpose==='rules'));
const capabilityPluginState=ref('');
const mappingKey='platform-upstream-model';
const dispatchKey='platform-operation-dispatch';
const nativePluginGroups:Record<string,PolicyMenuItem['group']>={ai:'traffic',auth:'access',security:'access',transform:'messages',traffic:'traffic',o11y:'diagnostics'};
const capabilityDirectory=computed<PolicyMenuItem[]>(()=>items.value.map(row=>{
 const presentation=policyPresentation[row.policyField]||installedPolicyPresentation(row.name);
 const draft=props.capabilityPlugins?.draftFields?.[row.policyField];
 const summary=row.name===dispatchKey?props.capabilityPlugins?.matchSummary:row.name===mappingKey?props.capabilityPlugins?.mappingSummary:'';
 return {...presentation,group:presentation.group==='other'?(nativePluginGroups[row.nativeCategory]||presentation.group):presentation.group,
   key:row.name,title:row.title,task:row.higressListed?row.description:row.description||presentation.task,
   aliases:`${presentation.aliases} ${row.name}`,scope:summary,current:Boolean(row.configured||draft?.configured),
   state:row.inherited?'继承':row.configured&&row.enabled===false?'已停用':draft?.configured?'待发布':undefined};
}));
function pluginCanEdit(row:any){
 return !props.capabilityPlugins?.busy && (!!row?.editable || !!props.capabilityPlugins?.draftFields?.[row?.policyField]);
}
function editCapabilityPlugin(item:PolicyMenuItem){
 const row=items.value.find(entry=>entry.name===item.key);
 if(!row||!pluginCanEdit(row))return;
 if(row.marketPolicy||props.capabilityPlugins?.draftFields?.[row.policyField])emit('editPolicy',row);
 else void edit(row);
}
function capabilityConfigurationPath(name:string){
 const request=props.capabilityPlugins!;
 return '/platform/gateway/configurations/capability-plugins/'+encodeURIComponent(name)+'/configuration?'+query({capability:request.capability,iface:request.iface});
}
const sharedDirectory=computed(()=>props.pluginPurpose==='rules'&&!fixedTarget.value);
const governanceScopes = [
 {key:'ROUTE', title:'单个接口', description:'只调整选中接口上的规则。'},
 {key:'DOMAIN', title:'域名', description:'调整绑定在指定域名上的规则。'},
 {key:'SCOPED', title:'服务与组合范围', description:'新建或编辑覆盖多个目标的规则。'},
 {key:'GLOBAL', title:'全平台默认', description:'维护平台默认规则，请核对影响范围。'},
] as const;
type GovernanceScope = typeof governanceScopes[number]['key'];
const sharedScope=ref<GovernanceScope>();
const creatingSharedRule=ref(false);
const routeChoices=computed(()=>props.routes.filter(row=>!row.internal));
const routeDirectory=computed(()=>fixedTarget.value||sharedDirectory.value&&sharedScope.value==='ROUTE');
const title=computed(()=>props.pluginPurpose==='capture'?'采集服务设置':props.initialKind==='plugins'?'治理策略与采集配置':'共享资源配置');
const visibleItems=computed(()=>items.value.filter(row=>{
 if(kind.value!=='plugins'||!props.pluginPurpose)return true;
 if(props.pluginPurpose==='capture')return row.managementMode==='CAPTURE_RUNTIME';
 if(props.pluginPurpose==='rules'&&row.systemManaged)return false;
 if(sharedScope.value==='SCOPED')return row.managementMode==='SCOPED_RULES';
 if(['CAPTURE_RUNTIME','AUTHORIZATION','TRIAL_TARGET','SCOPED_RULES'].includes(row.managementMode))return false;
 if(routeDirectory.value){
  if(row.editScope==='GLOBAL'||row.editTarget&&row.editTarget!==target.value)return false;
  if(fixedTarget.value)return !row.managementMode&&!row.name.startsWith('platform-')&&(row.configured||row.editable);
  if(dedicatedRuleKeys.has(row.name))return false;
  if(row.managementMode==='BUSINESS_POLICY')return true;
  return !row.name.startsWith('platform-')&&(row.configured||row.editable);
 }
 return !row.editTarget&&!row.editScope&&!row.name.startsWith('platform-')&&
   (row.configured||(scope.value==='GLOBAL'&&['geo-ip','log-request-response'].includes(row.name)));
}));
const governanceItems=computed<PolicyMenuItem[]>(()=>[
 ...(routeDirectory.value&&!fixedTarget.value ? dedicatedRouteRules.map(rule=>{
  const installed=items.value.find(row=>row.name===rule.key);
  return {
   ...installedPolicyPresentation(rule.key),...rule,
   current:Boolean(installed?.configured&&installed.editScope!=='GLOBAL'),
  };
 }) : []),
 ...visibleItems.value.map(rule=>{
  const title=typeof rule.title==='string'?rule.title:rule.name;
  return {
   ...installedPolicyPresentation(rule.name), key:rule.name,
   title:routeRuleTitles[rule.name]||title.replace(/^(业务治理|已关闭|治理配置|访问鉴权) · /,''),
   current:Boolean(rule.configured),
  };
 }),
]);
function governanceRule(key:string){return visibleItems.value.find(rule=>rule.name===key);}
const filtered=computed(()=>visibleItems.value.filter(x=>(x.name+' '+(typeof x.title==='string'?x.title:'')).toLowerCase().includes(search.value.toLowerCase()))),label=computed(()=>props.pluginPurpose==='capture'?'采集组件':props.pluginPurpose==='rules'?'治理规则':kinds.find(x=>x.value===kind.value)?.label);
// Remember accepted mutations while this workspace is open, without retaining form credentials.
const pending=new Map<string,{operation:Operation;removed:boolean}>();
let operationKey='',tracker:AbortController|undefined;let alive=true,loadGeneration=0,editorGeneration=0;
onMounted(()=>{
 if(!sharedDirectory.value){void load();return;}
 const initial=governanceScopes.find(choice=>choice.key===props.initialScope);
 if(initial)void chooseSharedScope(initial.key);
});
onBeforeUnmount(()=>{alive=false;loadGeneration++;editorGeneration++;tracker?.abort()});
function suffix(){return '?'+query({scope:kind.value==='plugins'?scope.value:'GLOBAL',target:kind.value==='plugins'?target.value:''})}
function base(){return '/platform/gateway/configurations/'+kind.value}
async function load(){
 const generation=++loadGeneration;
 error.value='';
 if(sharedDirectory.value&&(!sharedScope.value||(['ROUTE','DOMAIN'].includes(scope.value)&&!target.value))){
  items.value=[];loading.value=false;return;
 }
 loading.value=true;
 if(!fixedTarget.value&&!sharedDirectory.value)items.value=[];
 try{
  const request=props.capabilityPlugins;
  const result=await api<{items:any[],routeState?:string,target?:string}>(request
    ? '/platform/gateway/configurations/capability-plugins?'+query({capability:request.capability,iface:request.iface})
    : base()+suffix());
  if(alive&&generation===loadGeneration){
   items.value=result.items;
   if(request){target.value=result.target||'';scope.value='ROUTE';capabilityPluginState.value=result.routeState||'';}
  }
 }catch(e){if(alive&&generation===loadGeneration)error.value=nativeErrorMessage(e)}
 finally{if(alive&&generation===loadGeneration)loading.value=false}
}
async function sharedRuleCreated(){
 creatingSharedRule.value=false;
 notify('共享规则已保存。');
 emit('saved');
 await load();
}
function openGovernancePolicy(item:PolicyMenuItem){
 const rule=governanceRule(item.key);
 if(rule)void edit({...rule,title:item.title});
}
function routeName(row:any){
 const paths=row.paths?.map((entry:any)=>entry.path).filter(Boolean);
 return paths?.length ? paths.join(' / ') : row.name;
}
async function chooseSharedScope(next:GovernanceScope){
 const generation=++loadGeneration;
 sharedScope.value=next;scope.value=next==='SCOPED'?'GLOBAL':next;
 target.value='';items.value=[];error.value='';loading.value=false;
 if(next!=='DOMAIN'){await load();return;}
 domains.value=[];loading.value=true;
 try{
  const result=await api<{items:any[]}>('/platform/gateway/configurations/domains');
  if(alive&&generation===loadGeneration)domains.value=result.items;
 }catch(e){if(alive&&generation===loadGeneration)error.value=nativeErrorMessage(e)}
 finally{if(alive&&generation===loadGeneration)loading.value=false}
}
function changeKind(value:string){savedAiRoute.value=false;kind.value=value;search.value='';scope.value='GLOBAL';target.value='';load()}
async function changeScope(){error.value='';if(scope.value==='DOMAIN'){try{domains.value=(await api<{items:any[]}>('/platform/gateway/configurations/domains')).items;target.value=domains.value[0]?.name||'';if(!target.value){items.value=[];error.value='请先由超管在 Higress 登记域名，再配置该范围的插件。';return}}catch(e){error.value=nativeErrorMessage(e);items.value=[];return}}else target.value=scope.value==='ROUTE'?(props.routes.find(x=>!x.internal)?.name||''):'';load()}
function resetFeedback(){
 tracker?.abort();tracker=undefined;tracking.value=false;lookupFailed.value=false;
 operation.value=undefined;operationKey='';writeUncertain.value=false;editorError.value='';refreshingEditor.value=false;
}
function currentEditor(generation:number){return alive&&generation===editorGeneration}
function resumeAccepted(path:string){
 const previous=pending.get(path);if(!previous)return false;
 if(previous.removed&&selected.value)selected.value={name:selected.value.name,editable:false,removed:true};
 operationKey=path;operation.value=previous.operation;void track();return true;
}
async function edit(row:any,failInEditor=false){
 if(saving.value||props.capabilityPlugins&&(!row.editable||!target.value||row.editScope&&row.editScope!=='ROUTE'||row.editTarget&&row.editTarget!==target.value))return;
 const generation=++editorGeneration;
 error.value='';if(failInEditor){refreshingEditor.value=true;editorError.value='';}
 try{
  if(kind.value==='plugins'&&row.editScope&&row.editScope!==scope.value){
   scope.value=row.editScope;target.value=row.editScope==='ROUTE'?(row.editTarget||props.routes.find(x=>x.managed&&!x.internal)?.name||''):'';await load();
  }else if(kind.value==='plugins'&&row.editTarget&&row.editTarget!==target.value){target.value=row.editTarget;await load()}
  if(!currentEditor(generation))return;
  const path=props.capabilityPlugins?capabilityConfigurationPath(row.name):base()+'/'+encodeURIComponent(row.name)+suffix();
  const result=await api<any>(path);
  if(!currentEditor(generation))return;
  if(!props.capabilityPlugins&&kind.value==='plugins'&&result.editable&&!result.readOnly&&!result.managementMode){
   try{
    const form=await api<{available:boolean,schema?:FormSchema}>(base()+'/'+encodeURIComponent(row.name)+'/form');
    if(form?.available&&form.schema)result.formSchema=form.schema;
   }catch(e){result.formReadError=nativeErrorMessage(e);}
   if(!currentEditor(generation))return;
  }
  resetFeedback();providerKey.value='';attempt.value=crypto.randomUUID();
  selected.value={...result,catalogTitle:row.title||row.catalogTitle,advisory:row.advisory};draft.value=JSON.stringify(result.editableConfiguration,null,2);
  resumeAccepted(path);
 }catch(e){if(currentEditor(generation)){if(failInEditor)editorError.value=nativeErrorMessage(e);else error.value=nativeErrorMessage(e)}}
 finally{if(currentEditor(generation))refreshingEditor.value=false}
}
async function refreshSelected(){
 const before=selected.value,generation=editorGeneration;
 if(!before||refreshingEditor.value||tracking.value)return;
 refreshingEditor.value=true;editorError.value='';
 await load();if(!currentEditor(generation))return;
 refreshingEditor.value=false;
 if(error.value){editorError.value=error.value;return}
 let current=items.value.find(x=>x.name===before.name);
 if(!current&&kind.value==='plugins'&&before.managementMode==='BUSINESS_POLICY'){
  const candidates=items.value.filter(x=>x.title===before.catalogTitle&&x.editTarget===before.publicationRoute);
  if(candidates.length===1)current=candidates[0];
 }
 if(!current){editorError.value='配置身份已变化，请关闭后从最新列表重新打开。';return}
 await edit(current,true);
}
function close(){
 if(saving.value)return;
 editorGeneration++;resetFeedback();selected.value=undefined;confirmDelete.value=undefined;
 draft.value='';providerKey.value='';routeProviders.value=[];error.value='';
}
function showWriteError(e:unknown){
 if(e instanceof ApiError&&(e.code==='NATIVE_WRITE_UNCERTAIN'||
  (e.status===0||e.status>=500)&&!['NATIVE_WRITER_BUSY','CSRF_UNAVAILABLE'].includes(e.code))){
  writeUncertain.value=true;return;
 }
 editorError.value=nativeErrorMessage(e);
}
function accepted(result:Operation|undefined,path:string){
 if(!result||!operationTerminal(result.state)&&!result.operationId){writeUncertain.value=true;return;}
 operation.value=result;
 if(result.state==='SUCCEEDED')completed();
 else if(!operationTerminal(result.state)){
  pending.set(path,{operation:result,removed:Boolean(selected.value?.removed)});operationKey=path;void track();
 }
}
async function save(){
 const row=selected.value,generation=editorGeneration;if(!row?.editable||editorLocked.value)return;
 saving.value=true;editorError.value='';
 try{
  resourceFields.value?.validate();pluginFields.value?.validate();nativeFields.value?.validate();aiRouteFields.value?.validate();
  const configuration=JSON.parse(draft.value);
  if(!configuration||Array.isArray(configuration)||typeof configuration!=='object')throw new Error('完整配置必须是 JSON 对象。');
  const path=props.capabilityPlugins?capabilityConfigurationPath(row.name):row.creation?base():base()+'/'+encodeURIComponent(row.name)+suffix();
  const result=await api<Operation>(path,{
   method:row.creation?'POST':'PUT',body:row.creation?{name:createName.value.trim(),configuration,credential:row.credentialRequired?providerKey.value:undefined}:{configuration},
   version:row.creation?undefined:row.configurationVersion,idem:attempt.value,
  });
  if(currentEditor(generation)){saving.value=false;accepted(result,path);}
 }catch(e){if(currentEditor(generation))showWriteError(e)}
 finally{if(currentEditor(generation))saving.value=false}
}
async function beginCreate(){
 if(saving.value)return;
 const generation=++editorGeneration;
 savedAiRoute.value=false;error.value='';
 try {
  const template=await api(base()+'/_template');
  if(!currentEditor(generation))return;
  const configuration = template.configuration;
  if (kind.value === 'ai-routes' && props.initialProvider) {
   const { items } = await api<{ items: { name: string, managed: boolean }[] }>('/platform/gateway/configurations/ai-providers');
   if(!currentEditor(generation))return;
   if (!items.some(item => item.name === props.initialProvider)) throw new Error('此 AI 服务提供者已不存在，请返回上游服务资源刷新。');
   routeProviders.value = items;
   configuration.pathPredicate.matchValue = '';
   configuration.modelPredicates = [{ matchType: 'EQUAL', matchValue: '' }];
   configuration.upstreams = [{ provider: props.initialProvider, weight: 100 }];
   configuration.authConfig = { enabled: true, allowedConsumers: [] };
  }
  resetFeedback();createName.value='';providerKey.value='';attempt.value=crypto.randomUUID();
  selected.value={name:'新配置',creation:true,editable:true,credentialRequired:template.credentialRequired,credentialLabel:template.credentialLabel,configurationFormat:template.configurationFormat};
  draft.value=JSON.stringify(configuration,null,2);resumeAccepted(base());
 }catch(e){if(currentEditor(generation))error.value=nativeErrorMessage(e)}
}
async function beginDelete(row:any){
 if(saving.value)return;
 const generation=++editorGeneration;error.value='';
 try{
  const path=props.capabilityPlugins?capabilityConfigurationPath(row.name):base()+'/'+encodeURIComponent(row.name)+suffix();
  const result=await api(path);
  if(currentEditor(generation)){
   resetFeedback();
   if(pending.has(path)){
    selected.value=result;draft.value=JSON.stringify(result.editableConfiguration,null,2);resumeAccepted(path);
   }else{confirmDelete.value=result;attempt.value=crypto.randomUUID();}
  }
 }catch(e){if(currentEditor(generation))error.value=nativeErrorMessage(e)}
}
async function remove(){
 const row=confirmDelete.value,generation=editorGeneration;if(!row||editorLocked.value)return;
 saving.value=true;editorError.value='';
 try{
  const path=props.capabilityPlugins?capabilityConfigurationPath(row.name):base()+'/'+encodeURIComponent(row.name)+suffix();
  const result=await api<Operation>(path,{method:'DELETE',version:row.configurationVersion,idem:attempt.value});
  if(currentEditor(generation)){
   confirmDelete.value=undefined;selected.value={name:row.name,editable:false,removed:true};
   saving.value=false;accepted(result,path);
  }
 }catch(e){if(currentEditor(generation))showWriteError(e)}
 finally{if(currentEditor(generation))saving.value=false}
}
function completed(){
 const removed=Boolean(selected.value?.removed),shouldClose=selected.value?.creation||removed;
 savedAiRoute.value=kind.value==='ai-routes'&&!removed;
 if(!savedAiRoute.value)notify(removed?'配置已删除。':'配置已保存并应用。');
 emit('saved');if(shouldClose||props.capabilityPlugins)close();void load();
}
async function track(){
 const started=operation.value,generation=editorGeneration,key=operationKey;
 if(!alive||!started?.operationId||operationTerminal(started.state)||tracking.value)return;
 const control=new AbortController();tracker=control;tracking.value=true;lookupFailed.value=false;
 try{
  const result=await followOperation(async signal=>{
   const result=await api<Operation>('/capability-operations/'+encodeURIComponent(started.operationId),{
    signal:AbortSignal.any([signal,AbortSignal.timeout(10000)]),
   });
   if(result?.operationId!==started.operationId||!result.state)throw new Error('配置执行结果不匹配');
   return result;
  },value=>{
   if(!currentEditor(generation))return;
   operation.value=value;
   const saved=pending.get(key);
   if(saved&&operationTerminal(value.state))pending.delete(key);
   else if(saved)saved.operation=value;
  },control.signal);
  if(currentEditor(generation)&&!control.signal.aborted&&result.state==='SUCCEEDED')completed();
 }catch{if(currentEditor(generation)&&!control.signal.aborted)lookupFailed.value=true}
 finally{if(tracker===control){tracker=undefined;tracking.value=false}}
}
function closeAndReload(){close();void load()}
defineExpose({load});
</script>
<template>
<div v-if="capabilityPlugins" class="route-plugin-directory">
  <div v-if="error && !selected" role="alert" class="notice">{{ error }} <button type="button" @click="load">重新读取</button></div>
  <p v-if="loading" role="status" class="small muted">正在读取插件…</p>
  <p v-if="capabilityPluginState==='UNAVAILABLE'" class="notice">无法确认此接口的网关路由，暂不可修改插件。</p>
  <PolicyNavigator v-show="!loading && !error" :items="capabilityDirectory" current-label="已配置" inactive-label="未配置" show-applied-first plugins>
    <template #action="{item}">
      <button type="button" :aria-label="'编辑'+item.title"
        :disabled="!pluginCanEdit(items.find(row=>row.name===item.key))" @click="editCapabilityPlugin(item)">编辑</button>
    </template>
  </PolicyNavigator>
</div>
<component v-if="sharedDirectory || (fixedTarget && !capabilityPlugins)" :is="sharedDirectory?'section':'div'" :class="{'panel shared-configurations':sharedDirectory}">
  <template v-if="sharedDirectory">
    <div class="head"><h2>{{title}}</h2><button v-if="sharedScope==='SCOPED'" type="button" @click="creatingSharedRule=true">新增共享规则</button></div>
    <div class="tabs" aria-label="治理范围"><button v-for="choice in governanceScopes" :key="choice.key" type="button"
      :title="choice.description" :class="{active:sharedScope===choice.key}" @click="chooseSharedScope(choice.key)">{{choice.title}}</button></div>
    <label v-if="sharedScope==='ROUTE'" class="field">接口<select v-model="target" @change="load"><option value="">选择接口</option><option v-for="route in routeChoices" :key="route.name" :value="route.name">{{routeName(route)}}</option></select></label>
    <label v-if="sharedScope==='DOMAIN'" class="field">域名<select v-model="target" @change="load"><option value="">选择域名</option><option v-for="domain in domains" :key="domain.name" :value="domain.name">{{domain.name==='higress-default-domain'?'缺省域名':domain.name}}</option></select></label>
  </template>
  <p v-if="loading" role="status" class="small muted">正在读取规则…</p>
  <div v-if="error && !selected" class="notice" role="alert">{{ error }}
    <button type="button" @click="sharedScope==='DOMAIN'&&!target ? chooseSharedScope('DOMAIN') : load()">重新读取</button>
  </div>
  <PolicyNavigator v-if="(fixedTarget||sharedScope==='GLOBAL'||sharedScope==='SCOPED'||target)&&(!loading||items.length)&&(!error||items.length)"
    :key="(sharedScope||'ROUTE')+'/'+target" :items="governanceItems" current-label="已配置" inactive-label="未配置"
    :empty-label="sharedScope==='SCOPED'?'当前暂无服务或组合范围的规则。':undefined">
    <template #action="{item}">
      <component v-if="routeDirectory&&!fixedTarget&&dedicatedRuleKeys.has(item.key)" :is="dedicatedEditors[item.key as keyof typeof dedicatedEditors]"
                 :target="target" @saved="load"/>
      <RouterLink v-else-if="publishedConfigurationLink(governanceRule(item.key)||{})" :to="publishedConfigurationLink(governanceRule(item.key)!)!">管理配置</RouterLink>
      <button v-else type="button" :aria-label="(governanceRule(item.key)?.editable?'配置':'查看') + item.title" @click="openGovernancePolicy(item)">
        {{ governanceRule(item.key)?.editable ? '配置' : '查看' }}
      </button>
    </template>
  </PolicyNavigator>
</component>
<SharedGovernanceCreate v-if="creatingSharedRule" :routes="routeChoices" @close="creatingSharedRule=false" @saved="sharedRuleCreated" />
<section v-if="!fixedTarget && !sharedDirectory" class="panel shared-configurations"><div class="head"><div><h2>{{title}}</h2><p v-if="pluginPurpose==='capture'" class="small muted">查看采集组件的启用状态与投递参数，市场只读。</p><p v-else-if="kind==='plugins'&&!fixedTarget" class="small muted">先选择作用范围，再编辑规则。</p></div><div class="actions"><button @click="load">刷新配置</button><button v-if="kind!=='plugins'" @click="beginCreate">新增{{label}}</button></div></div>
<p v-if="savedAiRoute" class="notice" role="status">模型路由已保存。网关同步后可调用。</p>
<div v-if="!pluginPurpose" class="tabs" aria-label="配置类别"><button v-for="item in kinds" :key="item.value" :class="{active:kind===item.value}" @click="changeKind(item.value)">{{item.label}}</button></div><div v-if="kind==='plugins'&&pluginPurpose!=='capture'&&!fixedTarget" class="scope-picker"><label class="field">生效范围<select v-model="scope" @change="changeScope"><option value="GLOBAL">平台全局</option><option value="ROUTE" :disabled="!routes.length">指定路由</option><option value="DOMAIN">指定域名</option></select></label><label v-if="scope==='ROUTE'" class="field">路由<select v-model="target" @change="load"><option v-for="route in routes" :key="route.name" :value="route.name">{{route.name}}</option></select></label><label v-if="scope==='DOMAIN'" class="field">已登记域名<select v-model="target" @change="load"><option v-for="domain in domains" :key="domain.name" :value="domain.name">{{domain.name==='higress-default-domain'?'缺省域名':domain.name}}</option></select></label></div><div class="toolbar"><input v-model="search" :aria-label="'搜索'+label" :placeholder="'搜索'+label"></div><RemoteState :loading="loading" :error="selected?'':error" :empty="!loading&&!error&&filtered.length===0" @retry="load"><div class="table-wrap"><table><thead><tr><th>{{label}}</th><th>管理方式</th><th v-if="kind==='plugins'">配置状态</th><th>操作</th></tr></thead><tbody><tr v-for="row in filtered" :key="row.name"><td class="resource-name">{{typeof row.title==='string'?row.title:row.name}}<small v-if="typeof row.title==='string'&&row.title!==row.name">{{row.name}}</small><span v-if="row.advisory" class="tag" :title="row.advisory">不建议单独使用</span></td><td><span class="tag">{{row.systemManaged?'系统维护 · 只读':row.managed?'能力管理':'管理员维护'}}</span></td><td v-if="kind==='plugins'"><span class="tag">{{row.configured?'已有配置':'尚未配置'}}</span></td><td><RouterLink v-if="row.managementMode==='TRIAL_TARGET'" to="/manage">去能力管理设置试用</RouterLink><RouterLink v-else-if="publishedConfigurationLink(row)" :to="publishedConfigurationLink(row)!">管理配置</RouterLink><button v-else @click="edit(row)">{{row.systemManaged?'查看运行配置':row.editable?'编辑配置':row.editScope&&!row.readOnly?'配置所属范围':'查看配置归属'}}</button><button v-if="row.deletable&&row.managementMode!=='TRIAL_TARGET'" @click="beginDelete(row)">删除配置</button></td></tr></tbody></table></div></RemoteState></section><Modal v-if="selected" :title="selected.removed?'删除配置':selected.catalogTitle||label+'配置'" :dismissible="!saving" @close="close"><p v-if="selected.managementMode==='TRIAL_TARGET'" class="notice">试用目标请在所属能力的试用配置中管理，不影响正式模型路由。 <RouterLink to="/manage">去能力管理设置试用</RouterLink></p><p v-else-if="selected.readOnly" class="notice">运行配置仅供查看。 <RouterLink v-if="publishedConfigurationLink(selected)" :to="publishedConfigurationLink(selected)!">管理配置</RouterLink></p><p v-else-if="!linkedAiRouteCreation&&!selected.removed" class="notice">{{kind==='plugins'?'生效范围：'+(selected.managementMode==='SCOPED_RULES'?'下方所选规则':selected.managementMode==='CAPTURE_RUNTIME'?'当前采集插件的全部生效范围':selected.managementMode==='AUTHORIZATION'&&scope==='GLOBAL'?'下方所选授权路由':scope==='GLOBAL'?'平台全局':scope==='ROUTE'?(fixedTarget?'当前接口':'指定接口'):'指定域名')+(target&&!fixedTarget?' · '+target:'')+'。':''}}{{selected.creation?'新建时检查名称冲突，不会覆盖同名配置。':'保存时校验最新版本，隐藏凭据保留在原位置即可保持不变。'}}</p><dl v-if="selected.managementMode==='CAPTURE_RUNTIME' && selected.systemManaged" class="capture-runtime-view">
  <dt>运行状态</dt><dd>{{selected.configuration?.enabled === true ? '已启用' : '未启用'}}</dd>
  <dt>投递服务</dt><dd>{{selected.configuration?.settings?.runtime?.collector_authority || '—'}}</dd>
  <dt>投递集群</dt><dd>{{selected.configuration?.settings?.runtime?.collector_cluster || '—'}}</dd>
  <dt v-if="selected.configuration?.settings?.runtime?.request_context !== undefined">请求上下文关联</dt><dd v-if="selected.configuration?.settings?.runtime?.request_context !== undefined">{{selected.configuration.settings.runtime.request_context ? '开启' : '关闭'}}</dd>
  <dt v-if="selected.configuration?.settings?.runtime?.mcp_session_link !== undefined">MCP 会话关联</dt><dd v-if="selected.configuration?.settings?.runtime?.mcp_session_link !== undefined">{{selected.configuration.settings.runtime.mcp_session_link ? '开启' : '关闭'}}</dd>
</dl><p v-if="selected.advisory" class="notice">{{selected.advisory}}</p><p v-if="selected.description||selected.editNotice" class="notice">{{selected.editNotice||selected.description}}</p><div v-if="selected.managementMode!=='TRIAL_TARGET'&&!selected.readOnly&&!selected.editable&&selected.editScope==='ROUTE'" class="scope-picker"><label class="field">选择需要配置的路由<select v-model="target"><option v-for="route in routes.filter(x=>!x.internal)" :key="route.name" :value="route.name">{{route.name}}</option></select></label><button @click="edit({...selected,editTarget:target})">编辑此路由配置</button></div><form v-if="selected.editable&&!selected.readOnly&&selected.managementMode!=='TRIAL_TARGET'" :id="configurationFormId" @submit.prevent="save"><fieldset class="configuration-fields" :disabled="editorLocked"><template v-if="selected.creation"><p v-if="!linkedAiRouteCreation" class="notice">新增共享资源配置。能力发布与应用授权请使用能力管理。</p><p v-if="kind==='ai-routes' && !linkedAiRouteCreation" class="small muted">模型入口使用前缀匹配。</p><label class="field">配置名称<input v-model="createName" required maxlength="253" autocomplete="off"></label><label v-if="selected.credentialRequired" class="field">{{selected.credentialLabel}}<input v-model="providerKey" type="password" required autocomplete="off"></label></template><template v-if="linkedAiRouteCreation">
  <AiRouteFields ref="aiRouteFields" v-model="parsedDraft" :providers="routeProviders" prefix-only />
  <AccessPolicyFields :model-value="parsedDraft.authConfig"
    @update:model-value="parsedDraft={...parsedDraft,authConfig:$event}" />
</template><ResourceConfigurationFields v-if="kind==='ai-providers'" ref="resourceFields" v-model="parsedDraft" :kind="kind" :creation="selected.creation"/><PluginSettingsEditor v-if="kind==='plugins'&&selected.managementMode" :key="selected.configurationVersion" ref="pluginFields" v-model="parsedDraft" :plugin-name="selected.policyType||selected.name" :mode="selected.managementMode" :strict-scope="selected.strictScope===true" :policy-field="selected.policyField" :protocol="selected.protocol" :routes="routes" :scoped-authorization="selected.scopedAuthorization"/><template v-if="kind==='plugins'&&!selected.managementMode"><label class="check"><input type="checkbox" :checked="parsedDraft.enabled" @change="parsedDraft={...parsedDraft,enabled:($event.target as HTMLInputElement).checked}"> 在此范围启用</label><NativePluginFields :key="selected.configurationVersion" ref="nativeFields" :name="selected.name" :schema="selected.formSchema" :scope="selected.scope || scope" :form-read-error="selected.formReadError" require-form :enabled="parsedDraft.enabled" :model-value="parsedDraft.settings||{}" @update:model-value="parsedDraft={...parsedDraft,settings:$event}"/></template><details v-if="kind!=='plugins'" class="expert-editor"><summary>高级设置</summary><p class="small muted">需要核对原始字段名称或处理特殊参数时，可在这里编辑。</p><label class="field">完整可编辑配置<textarea v-model="draft" rows="18" class="configuration" aria-label="完整可编辑配置" spellcheck="false" :disabled="editorLocked"/></label></details><p v-if="selected.runtimeState==='NOT_DEPLOYED'" class="small muted">当前为尚未部署的历史规则。</p></fieldset><button v-if="!linkedAiRouteCreation" type="submit" class="primary" :disabled="editorLocked">{{saving?'正在提交…':kind==='ai-routes'?'保存模型路由':'保存并应用配置'}}</button>
</form>
<template v-if="linkedAiRouteCreation" #footer>
 <div class="actions">
  <button type="button" :disabled="saving" @click="close">{{operation||writeUncertain?'关闭':'取消'}}</button>
  <button type="submit" class="primary" :form="configurationFormId" :disabled="editorLocked">
   {{ saving ? '正在保存…' : '保存模型路由' }}
  </button>
 </div>
</template><div v-if="message" class="notice operation-result">
 <p role="status">{{message}}</p>
 <button v-if="tracking&&operation&&!operationTerminal(operation.state)" type="button" disabled>正在查询结果…</button>
 <button v-else-if="lookupFailed" type="button" @click="track">查询执行结果</button>
 <template v-else-if="writeUncertain||operation&&operationTerminal(operation.state)">
  <button v-if="selected.creation||selected.removed" type="button" @click="closeAndReload">返回并刷新配置列表</button>
  <button v-else type="button" :disabled="refreshingEditor" @click="refreshSelected">{{refreshingEditor?'正在读取…':'读取最新配置'}}</button>
  <small v-if="!selected.creation&&!selected.removed&&operation?.state!=='SUCCEEDED'">读取成功后会替换当前表单，未保存的改动不会带入。</small>
 </template>
</div>
<p v-if="editorError" role="alert" class="error">{{editorError}}</p>
<details v-if="!selected.creation&&!selected.removed"><summary>查看运行明细（只读，凭据已隐藏）</summary><pre>{{JSON.stringify(selected.configuration,null,2)}}</pre></details>
</Modal>
<Modal v-if="confirmDelete" title="删除配置" :dismissible="!saving" @close="close">
<p>确认删除 {{confirmDelete.name}}？引用该配置的调用可能受影响。中台托管接口将通过发布或下架流程处理。</p>
<p v-if="writeUncertain" class="notice" role="status">暂时无法确认是否已删除。请返回列表核对结果，不要重复提交。</p>
<p v-if="editorError" class="error" role="alert">{{editorError}}</p>
<div class="actions">
 <button v-if="writeUncertain" type="button" @click="closeAndReload">返回并刷新配置列表</button>
 <template v-else><button type="button" :disabled="saving" @click="close">取消</button><button type="button" class="danger" :disabled="editorLocked" @click="remove">{{saving?'正在提交…':'确认删除配置'}}</button></template>
</div>
</Modal>
</template>
<style scoped>
.plugin-list h2{margin-top:0}
.plugin-list input[type=search]{margin-bottom:12px;max-width:360px}
.plugin-list th[scope=row]{width:24%;text-align:left}
.plugin-list td:nth-child(3),.plugin-list td:last-child{white-space:nowrap}
.plugin-list td:last-child button:disabled{color:#657488;background:#f1f4f7;border-color:#dbe2ea;cursor:not-allowed;opacity:.72}
.plugin-setting{display:block;margin-top:4px;color:#536477;overflow-wrap:anywhere}
.all-plugins{max-height:31rem;overflow:auto}
.all-plugins thead{position:sticky;top:0;background:var(--surface,#fff);z-index:1}

.capture-runtime-view{display:grid;grid-template-columns:145px 1fr;gap:8px 12px}.capture-runtime-view dt{font-weight:600}.capture-runtime-view dd{margin:0;overflow-wrap:anywhere}
.configuration-fields { border:0; padding:0; margin:0; min-inline-size:0; }
.operation-result { display:flex; flex-wrap:wrap; align-items:center; gap:8px 12px; }
.operation-result p { margin:0; flex-basis:100%; overflow-wrap:anywhere; }
.operation-result small { flex-basis:100%; }

.shared-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; margin: 14px 0; }
.shared-actions p { margin: 0; }
.governance-scopes{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,190px),1fr));gap:8px;margin:0 0 20px}
.governance-scopes button{display:flex;flex-direction:column;align-items:start;gap:6px;min-width:0;padding:10px 12px;text-align:left}
.governance-scopes button[aria-pressed=true]{background:var(--primary-wash);border-color:var(--primary);color:var(--primary)}
.governance-scopes small{color:var(--muted);font-size:12px;font-weight:400;line-height:1.5}
.scope-target{max-width:440px}
.scope-picker{display:grid;grid-template-columns:minmax(140px,180px) minmax(0,1fr);gap:16px}.scope-picker .toolbar{align-items:end;margin:0}.scope-picker .field{min-width:0}.resource-name{overflow-wrap:anywhere;max-width:420px}.shared-configurations .head{gap:16px}.configuration{font:12px/1.65 ui-monospace,monospace;width:100%;box-sizing:border-box;resize:vertical}pre{max-height:420px;overflow:auto;white-space:pre-wrap;overflow-wrap:anywhere}details{margin:20px 0}summary{cursor:pointer}.tabs{flex-wrap:wrap}@media(max-width:760px){.scope-picker{grid-template-columns:1fr}.shared-configurations .head{flex-direction:column;align-items:start}}</style>
