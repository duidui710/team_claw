<script setup lang="ts">
import RestMcpTools from './RestMcpTools.vue';
import {restToolsIssue, type RestTools} from '../rest-mcp';
import ChatThinkingFields from '../components/ChatThinkingFields.vue';
import { capabilityConnectionTypes } from '../capability-labels';
import { acceptsAiService, allowsAiPathOverride, providerPath, resolvedAiPath, type InterfaceSpecification, type SelectedUpstream } from '../interface-specifications';
import GatewayConfigurations from './GatewayConfigurations.vue';
import { finishRuleMutation, type LiveGovernance } from '../routeGovernance';
import { applicable, policies } from '../policies';
import PublishedGatewayMeaning from './PublishedGatewayMeaning.vue';
import { refreshOnReturn } from '../refresh-on-return';
import { interfaceChoiceLabel } from '../capability-labels';
import { ApiError } from '../api';
import { entryRevision, interfaceIndex } from '../published-configuration';

import AdminManagedCapability from '../components/AdminManagedCapability.vue';import CapabilityCapture from '../components/CapabilityCapture.vue';import {cloneConfiguration} from '../configuration';import UpstreamSelect from '../components/UpstreamSelect.vue';import {mergePageItems} from '../paged-options';import {followOperation,isWaitingForGatewayConfig,operationLabel,operationTerminal,releaseProgress,retirementProgress,releaseSourceIssue} from '../operation-tracking';import GatewayDetails from '../components/GatewayDetails.vue';import {ref,computed,watch,nextTick,onMounted,onUnmounted} from 'vue';import {api,command,query,errorMessage,type Page} from '../api';import {useRemote} from '../useRemote';import {announceMarketUpdate,notify,isAdmin} from '../state';import RemoteState from '../components/RemoteState.vue';import Status from '../components/Status.vue';import Modal from '../components/Modal.vue';import PolicyEditor from '../components/PolicyEditor.vue';import ApplicationLimits from '../components/ApplicationLimits.vue';import PriceEditor from '../components/PriceEditor.vue';
const props = defineProps<{capabilityId: string; interfaceId?: string; revisionId?: string; initialPane?: string; native?: boolean}>();
const emit = defineEmits<{created: [id: string]; published: []; state: [value: {dirty: boolean; busy: boolean}]} >();
const includeArchived=ref(false),search=ref(''),appliedSearch=ref(''),loadingMore=ref(false),tracking=ref(false),trackingError=ref('');let trackingController:AbortController|undefined;let loadGeneration=0;const id=computed(()=>props.capabilityId),showCreate=ref(false),newName=ref(''),newType=ref('HTTP'),visibility=ref('PLATFORM'),busy=ref(false),error=ref(''),revision=ref<any>(),interfaces=ref<any[]>([]),selected=ref(0),pane=ref('base'),releaseImpact=ref<any>(),operation=ref<any>();const current=computed(()=>interfaces.value[selected.value]);
function managedPagePath(marketOnly:boolean, cursor?:string|null){
 return (marketOnly?'/capabilities/page?':'/market/capabilities/page?')+query({view:'managed',limit:50,q:appliedSearch.value,cursor});
}
const r=useRemote<any>(async signal=>{
 const scope=id.value;
 if(!scope){
  try{return await api<Page>(managedPagePath(false),{signal})}
  catch(e){
   if(!(e instanceof ApiError&&e.status===503&&e.code==='CATALOG_UNAVAILABLE'))throw e;
   return {...await api<Page>(managedPagePath(true),{signal}),marketOnly:true};
  }
 }
 const marketPath='/market/capabilities/'+scope;
 // Native capabilities have no market-owned version history.
 if(scope.startsWith('nativecap_')||scope.startsWith('gatewaycap-'))return {cap:await api(marketPath,{signal})};
 const capabilityPath='/capabilities/'+scope;
 const capRequest=api(capabilityPath,{signal});
 const activeRequest=capRequest.then(cap=>cap.activeRevisionId
  ?api(`${capabilityPath}/revisions/${cap.activeRevisionId}`,{signal}):undefined);
 const [marketCap,cap,revisions,activeRevision]=await Promise.all([
  api(marketPath,{signal}),capRequest,api<Page>(`${capabilityPath}/revisions/page?limit=50`,{signal}),activeRequest,
 ]);
 // Keep the active version selectable even when it predates the first history page.
 if(activeRevision&&!revisions.items.some(v=>v.revisionId===activeRevision.revisionId))revisions.items.push(activeRevision);
 const previouslyReleased=Boolean(cap.activeRevisionId)||revisions.items.some(v=>v.state==='RELEASED')
   ||(revisions.hasMore&&(await api<Page>(`${capabilityPath}/revisions/page?state=RELEASED&limit=1`,{signal})).items.length>0);
 return{cap,revisions,activeRevision,previouslyReleased,canManage:marketCap.canManage===true}
});
async function searchCapabilities(){appliedSearch.value=search.value.trim();loadGeneration++;await r.load()}
async function loadMore(kind:'capabilities'|'revisions'|'operations'){
 const generation=loadGeneration,scope=id.value,container=kind==='capabilities'?r.data.value:kind==='operations'?operationHistory.data.value:r.data.value?.revisions;if(!container?.hasMore||loadingMore.value)return;
 loadingMore.value=true;error.value='';try{
  const endpoint=kind==='capabilities'?managedPagePath(!!container.marketOnly,container.nextCursor):kind==='revisions'?`/capabilities/${scope}/revisions/page?`+query({limit:50,cursor:container.nextCursor}):'/capability-operations/page?'+query({capabilityId:scope,limit:20,cursor:container.nextCursor});
  const page=await api<Page>(endpoint);if(generation!==loadGeneration||scope!==id.value||(kind==='operations'&&container!==operationHistory.data.value))return;
  const key=kind==='capabilities'?'capabilityId':kind==='revisions'?'revisionId':'operationId';container.items=mergePageItems(container.items,page.items,(item:any)=>item[key]);container.hasMore=page.hasMore;container.nextCursor=page.nextCursor;
 }catch(e){if(generation===loadGeneration)error.value=errorMessage(e)}finally{loadingMore.value=false}
}
function stopTracking(){trackingController?.abort();trackingController=undefined;tracking.value=false;trackingError.value=''}
onUnmounted(()=>{loadGeneration++;stopTracking()});

const managedCapabilities=computed(()=>((r.data.value as any)?.items||[]).filter((c:any)=>includeArchived.value||c.status!=='ARCHIVED'));
const revisionLabels:Record<string,string>={DRAFT:'草稿',READY:'已校验',RELEASING:'发布中',RELEASED:'已发布',NONE:'尚未审核',PENDING:'待审核',APPROVED:'审核通过',REJECTED:'审核未通过'};
function stateLabel(value:string){return revisionLabels[value]||value}
const activeVersionLabel=computed(()=>{const cap=(r.data.value as any)?.cap;if(!cap?.activeRevisionId)return '尚未发布';const version=(r.data.value as any)?.revisions?.items?.find((v:any)=>v.revisionId===cap.activeRevisionId);return version?'修订 '+version.number:'已发布版本'});
const cap=computed(()=>r.data.value?.cap);
const canRename = computed(() => r.data.value?.canManage && cap.value?.status !== 'ARCHIVED');
const renameOpen = ref(false);
const renameName = ref('');
const renameInput = ref<HTMLInputElement>();
const renameSaving = ref(false);
const renameError = ref('');

async function openRename() {
 if (!canRename.value || launchBusy.value) return;
 renameName.value = cap.value.name;
 renameError.value = '';
 renameOpen.value = true;
 await nextTick();
 renameInput.value?.select();
}

async function saveName() {
 const current = cap.value;
 const name = renameName.value.trim();
 if (!renameOpen.value || renameSaving.value || !canRename.value || !name || name === current.name) return;
 const scope = id.value;
 const generation = loadGeneration;
 renameSaving.value = true;
 renameError.value = '';
 try {
  const updated = await api<{name: string; version: number}>(`/capabilities/${scope}`, {
   method: 'PATCH',
   body: {name, visibility: current.visibility},
   version: current.version,
  });
  announceMarketUpdate();
  if (generation !== loadGeneration || scope !== id.value) return;
  cap.value.name = updated.name;
  cap.value.version = updated.version;
  renameOpen.value = false;
  notify('能力名称已修改');
 } catch (failure) {
  if (generation !== loadGeneration || scope !== id.value) return;
  renameError.value = errorMessage(failure);
  if (failure instanceof ApiError && failure.code === 'VERSION_CONFLICT') {
   try {
    const latest = await api(`/capabilities/${scope}`);
    if (generation !== loadGeneration || scope !== id.value) return;
    Object.assign(cap.value, latest);
    renameError.value = '能力信息刚刚有更新，请核对名称后再保存。';
   } catch {
    renameError.value = '能力信息已更新，请刷新后重试。';
   }
  }
 } finally {
  renameSaving.value = false;
 }
}

const operationScopesSupported=computed(()=>cap.value?.operationScopesSupported===true);
const legacySpecifications: InterfaceSpecification[] = [
 {code:'HTTP',label:'通用 HTTP',purpose:'BUSINESS',fixed:false},
 {code:'MODEL',label:'OpenAI Chat Completions',purpose:'CHAT',method:'POST',path:'/v1/chat/completions',selector:'JSON',fixed:false},
 {code:'MCP_STREAMABLE_HTTP',label:'MCP Streamable HTTP',purpose:'TOOLS',fixed:false},
 {code:'OCR',label:'HTTP 识别接口',purpose:'BUSINESS',fixed:false},
];
const specifications=useRemote(signal=>api<InterfaceSpecification[]>('/interface-protocols',{signal}));
onMounted(()=>{void specifications.load()});
const protocolChoices=computed(()=>(specifications.data.value||legacySpecifications)
 .filter(p=>p.code!=='OCR'||current.value?.protocol==='OCR'));
const currentContract=computed(()=>protocolChoices.value.find(p=>p.code===current.value?.protocol));
const selectedUpstream = ref<SelectedUpstream>();
const modelProviderProtocol = computed(()=>acceptsAiService(currentContract.value));
const editableAiPath = computed(() => allowsAiPathOverride(currentContract.value));
const providerUpstream = computed(() => selectedUpstream.value?.aiProvider
  && selectedUpstream.value.upstreamId === current.value?.upstreamId ? selectedUpstream.value : undefined);
const resolvedProviderPath = computed(() => providerUpstream.value ? providerPath(providerUpstream.value, currentContract.value) : '');
watch([current, providerUpstream, resolvedProviderPath], ([iface, provider, path]) => {
  if (iface && !iface.restMcp && provider && modelProviderProtocol.value && editable.value)
    iface.upstreamPath = resolvedAiPath(iface.upstreamPath, path, currentContract.value);
});
const legacyModelPath=computed(()=>r.data.value?.activeRevision?.configuration?.interfaces?.some((item:any)=>
 item.key===current.value?.key&&item.protocol==='MODEL'&&!item.operation));
const editUpstreamModel=computed(()=>currentContract.value?.upstreamModelMapping&&
  operationScopesSupported.value&&!legacyModelPath.value&&!current.value?.aiRouting);
const draftBase=ref<string|null>(null);
// The presentation-only local backport does not add the server's publication-base column.
// Trust only drafts created by this editor against an observed, version-checked publication.
const localReadabilityBackport=!!document.querySelector('meta[name="platform-local-readability-backport"]');
const localDraftBases=new Map<string,string|null>();
const hasLocalDraftBase=(rev:any)=>localReadabilityBackport&&rev&&
 !Object.hasOwn(rev,'publicationBase')&&localDraftBases.has(rev.revisionId);
// The API uses an empty string for a revision created with no active release.
const knownDraftBase=(rev:any)=>(rev.publicationBase??(hasLocalDraftBase(rev)?localDraftBases.get(rev.revisionId):null))||null;
const launchError=ref('');
const stopReleaseDialog=ref(false);
const reviewDialog=ref(false);
let approvalKey='';
const rejectingReview=ref(false);
const reviewReason=ref('');
const savedInterfaces=ref('[]');
const interfaceIds=ref<(string|undefined)[]>([]); // Display-only identity; never added to submitted fields.
const saveError=ref('');
const saveFeedback=ref<HTMLElement>();
const interfaceKeyInput = ref<HTMLInputElement>();
const interfaceKeyChecked = ref(false);
const interfaceKeyPattern = /^[A-Za-z][A-Za-z0-9._-]{0,63}$/;
const chatPath='/v1/chat/completions';
const splitSupported=computed(()=>current.value?.protocol==='MODEL'&&
 current.value?.path?.endsWith(chatPath)&&current.value?.operation?.jsonField==='model'&&!!publicModel(current.value)&&!current.value?.aiRouting&&!!providerUpstream.value);
const splitTargets=computed<{model:string;weight?:number}[]>(()=>current.value?.nativeModelTargets??[]);
const splitWeight=computed(()=>current.value?.nativeModelTargets?.reduce((total:number,row:any)=>total+(Number(row.weight)||0),0)??0);
function setModelSplit(enabled:boolean){
 const iface=current.value;
 if(!enabled){delete iface.nativeModelTargets;return;}
 iface.nativeModelTargets=[{model:iface.upstreamModel||'',weight:50},{model:'',weight:50}];
 delete iface.upstreamModel;
}
function addModelTarget(){current.value.nativeModelTargets.push({model:'',weight:undefined});}

const chatProbeBody=JSON.stringify({messages:[{role:'user',content:'请回复 OK。'}]},null,2);
const methods=['GET','POST','PUT','PATCH','DELETE','HEAD','OPTIONS'];
function probeModel(iface:any) {
 try{
  const model=JSON.parse(iface.probe?.body||'{}')?.model;
  return typeof model==='string'?model:'';
 }catch{return '';}
}
function publicModel(iface:any) {
 return iface?.operation?.jsonValue ?? iface?.aiRouting?.logicalModel ?? probeModel(iface);
}
function setModel(value:string) {
 const i=current.value;
 const spec=currentContract.value;
 i.operation={method:spec?.method||'POST',jsonField:'model',jsonValue:value,
  ...(spec?.selector&&spec.selector!=='JSON'?{source:spec.selector}:{})};
 if(i.aiRouting)i.aiRouting.logicalModel=value;
}
function authorizationScope(iface:any) {
 return iface.operation?.jsonField!=null?'field':iface.operation?'method':'path';
}
function setAuthorizationScope(value:string) {
 const i=current.value;
 if(value==='path'){
  delete i.operation;
  if(!['GET','POST'].includes(i.probe.method))i.probe.method='POST';
  return;
 }
 i.operation={method:i.operation?.method||i.probe.method||'POST',
  ...(value==='field'?{jsonField:i.operation?.jsonField||'',jsonValue:i.operation?.jsonValue||''}:{})};
}
function prepareProbe(iface:any) {
 if(iface.restMcp||!iface.operation)return;
 const {method,jsonField,jsonValue}=iface.operation;
 iface.probe.method=method;
 if(jsonField==null)return;
 if(!jsonField.trim()||!jsonValue.trim())throw Error('请填写授权范围的字段名和匹配值。');
 let body;
 try{body=JSON.parse(iface.probe.body||'{}')}catch{throw Error('上线检查的请求正文须为 JSON 对象。');}
 if(body==null||typeof body!=='object'||Array.isArray(body))throw Error('上线检查的请求正文须为 JSON 对象。');
 iface.probe.body=JSON.stringify({...body,[jsonField]:jsonValue},null,2);
}

let revisionLoadSequence=0;
const revisionLoading=ref(false);
const versionHistoryOpen=ref(false);
const historyScope=computed(()=>versionHistoryOpen.value&&cap.value?.managementMode!=='EDIT_CONFIGURATION'&&cap.value?id.value:'');
const operationHistory=useRemote<Page|undefined>(async signal=>historyScope.value
 ?await api<Page>('/capability-operations/page?'+query({capabilityId:historyScope.value,limit:20}),{signal}):undefined);
watch([historyScope,cap],([scope],[previousScope])=>{
 if(scope||previousScope)void operationHistory.load();
});
const readCurrentButton=ref<HTMLButtonElement>();
function syncVersionHistory(event:Event){
 const details=event.currentTarget as HTMLDetailsElement;
 if(details.isConnected)versionHistoryOpen.value=details.open;
}
const missingLinkedInterface=ref(false);
const linkedInterface=computed(()=>props.interfaceId??'');
const linkedRevision=computed(()=>props.revisionId??'');
function chosenInterface(){
 const key=current.value?.key;
 if(!key)return missingLinkedInterface.value&&linkedInterface.value?{interfaceId:linkedInterface.value}:undefined;
 const stored=revision.value?.configuration?.interfaces?.find((entry:any)=>entry.key===key);
 return {interfaceId:stored?.interfaceId,key};
}
function openLinkedRevision(){
 const target=linkedInterface.value;
 const version=entryRevision(linkedRevision.value,target,cap.value?.activeRevisionId,r.data.value?.revisions?.items[0]?.revisionId);
 if(version)return openRevision(version,target?{interfaceId:target}:undefined);
 if(target)missingLinkedInterface.value=true;
}
watch([id,linkedInterface,linkedRevision],async ([scope],previous)=>{
 if(previous[0]===scope){
  if(scope&&!r.loading.value)await openLinkedRevision();
  return;
 }
 revisionLoadSequence++;
 revisionLoading.value=false;
 versionHistoryOpen.value=false;
 missingLinkedInterface.value=false;
 loadGeneration++;
 stopTracking();
 revision.value=undefined;interfaces.value=[];interfaceIds.value=[];selected.value=0;draftBase.value=null;
 savedInterfaces.value='[]';saveError.value='';error.value='';
 interfaceKeyChecked.value = false;
 renameOpen.value = false;
 operation.value=undefined;pane.value=props.initialPane==='policies'?'policies':!props.native&&props.initialPane==='trial'?'trial':'base';
 launchError.value='';reviewDialog.value=false;releaseImpact.value=undefined;stopReleaseDialog.value=false;
 await r.load();
 if(scope!==id.value)return;
 await restoreEntry(scope);
},{immediate:true});
async function restoreEntry(scope:string){
 if(scope!==id.value||!r.data.value)return;
 draftBase.value=r.data.value.cap?.activeRevisionId??null;
 if(scope)await openLinkedRevision();
 if(scope!==id.value)return;
 if(scope&&!linkedInterface.value&&!linkedRevision.value&&!revision.value&&!error.value&&r.data.value?.cap?.status==='DRAFT'&&r.data.value?.revisions){
  interfaces.value=[newInterface()];interfaceIds.value=[undefined];
  savedInterfaces.value=JSON.stringify(interfaces.value);
 }
 if(r.data.value?.cap?.operationId)void track(r.data.value.cap.operationId);
}
async function retryEntry(){
 const scope=id.value;await r.load();await restoreEntry(scope);
}
async function create(){busy.value=true;error.value='';try{const c=await command('/capabilities',{name:newName.value.trim(),type:newType.value,visibility:visibility.value});showCreate.value=false;emit('created',c.capabilityId)}catch(e){error.value=errorMessage(e)}finally{busy.value=false}}
function newInterface(){
 const protocol=({MODEL:'MODEL',MCP:'MCP_STREAMABLE_HTTP'} as Record<string,string>)[r.data.value?.cap.type]||'HTTP';
 const path=protocol==='MODEL'?chatPath:'';
 return {key:'',path,protocol,upstreamId:'',upstreamPath:path,probe:{method:'POST',body:protocol==='MODEL'?chatProbeBody:'',expectedStatus:200,readOnly:false}};
}
async function openRevision(rev:string,target?:{interfaceId?:string;key?:string}){
 if(!rev)return;
 const capability=id.value;
 const sequence=++revisionLoadSequence;revisionLoading.value=true;
 try{
  const loadedActive=r.data.value?.activeRevision;
  const result=loadedActive?.revisionId===rev ? loadedActive : await api(`/capabilities/${capability}/revisions/${rev}`);
  if(sequence!==revisionLoadSequence||capability!==id.value)return;
  setRevision(result);
  draftBase.value=result.state==='RELEASED'?result.revisionId:knownDraftBase(result);
  const index=interfaceIndex(result.configuration.interfaces,target);
  missingLinkedInterface.value=Boolean(linkedInterface.value&&target?.interfaceId&&index<0);
  interfaces.value=cloneConfiguration(result.configuration.interfaces);
  interfaceIds.value=interfaces.value.map(i=>i.interfaceId);
  for(const i of interfaces.value)delete i.interfaceId;
  savedInterfaces.value=JSON.stringify(interfaces.value);
  selected.value=Math.max(0,index);saveError.value='';launchError.value='';error.value='';
  interfaceKeyChecked.value = false;
 }catch(e){if(sequence===revisionLoadSequence&&capability===id.value)error.value=errorMessage(e)}
 finally{if(sequence===revisionLoadSequence)revisionLoading.value=false}
}
function discardDraftChanges(){
 return !unsaved.value||window.confirm('当前修改还没有保存。确定放弃这些修改吗？');
}
function chooseRevision(event:Event){
 const input=event.target as HTMLSelectElement;
 if(!discardDraftChanges()){
  input.value=revision.value?.revisionId||'';
  return;
 }
 void openRevision(input.value,chosenInterface());
}
async function loadCurrentConfiguration(event?:MouseEvent){
 if(launchBusy.value||!discardDraftChanges())return;
 const scope=id.value,target=chosenInterface();
 const restoreFocus=event?.currentTarget===document.activeElement;
 const generation=++loadGeneration;
 await r.load();
 if(generation!==loadGeneration||id.value!==scope||!r.data.value)return;
 const active=cap.value?.activeRevisionId;
 if(active){
  await openRevision(active,target);
  if(restoreFocus&&generation===loadGeneration&&document.activeElement===document.body){
   await nextTick();
   if(generation===loadGeneration&&document.activeElement===document.body)readCurrentButton.value?.focus();
  }
  return;
 }
 if(target?.interfaceId&&linkedInterface.value){missingLinkedInterface.value=true;return;}
 revisionLoadSequence++;
 revision.value=undefined;interfaces.value=[newInterface()];interfaceIds.value=[undefined];selected.value=0;
 draftBase.value=null;savedInterfaces.value=JSON.stringify(interfaces.value);
 saveError.value='';launchError.value='';error.value='';interfaceKeyChecked.value=false;
}
function newDraft(){
 if(unsaved.value||launchBusy.value||isArchived.value||missingLinkedInterface.value)return;
 if(staleConfiguration.value){void loadCurrentConfiguration();return;}
 revision.value=undefined;
 if(!interfaces.value.length){interfaces.value=[newInterface()];interfaceIds.value=[undefined];}
 savedInterfaces.value='[]';saveError.value='';launchError.value='';error.value='';
 interfaceKeyChecked.value = false;
}
function addInterface(){
 interfaces.value.push(newInterface());
 interfaceIds.value.push(undefined);
 selected.value=interfaces.value.length-1;
 interfaceKeyChecked.value = false;
}
function removeInterface(){
 interfaces.value.splice(selected.value,1);
 interfaceIds.value.splice(selected.value,1);
 selected.value=Math.min(selected.value,interfaces.value.length-1);
 interfaceKeyChecked.value=false;
}
function changeRestMode(config: RestTools | undefined, path: string | null){
 const iface=current.value;
 if(config)iface.restMcp=config;
 else delete iface.restMcp;
 iface.upstreamPath=path;
 if(config)iface.probe=null;
 else iface.probe={method:'POST',body:'',expectedStatus:200,readOnly:false};
}
function changeUpstream(id:string){
 const i=current.value;
 if(i.upstreamId===id)return;
 if(!i.restMcp && editableAiPath.value && [currentContract.value?.path,resolvedProviderPath.value].includes(i.upstreamPath))
  i.upstreamPath='';
 i.upstreamId=id;
}

function resolveUpstream(upstream:SelectedUpstream|undefined){
 selectedUpstream.value=upstream;
 if(editable.value && upstream?.upstreamId===current.value?.upstreamId && !upstream?.aiProvider && current.value)
  delete current.value.nativeModelTargets;
 if(editable.value && current.value && !current.value.restMcp && editableAiPath.value && upstream && upstream.upstreamId===current.value.upstreamId && !upstream.aiProvider && !current.value.upstreamPath)
  current.value.upstreamPath=currentContract.value?.path||'';
}
function changeProtocol(){
 const i=current.value;
 const spec=currentContract.value;
 if(i.aiRouting)i.upstreamId='';
 delete i.aiRouting;
 delete i.restMcp;
 delete i.operation;
 delete i.chatThinking;
 delete i.upstreamModel;
 delete i.nativeModelTargets;
 i.upstreamPath=providerUpstream.value&&acceptsAiService(spec)?providerPath(providerUpstream.value,spec):spec?.path||'';
 if(spec?.path)i.path=spec.path;
 if(spec?.path){
  i.probe={method:spec.method,body:spec.code==='MODEL'?chatProbeBody:JSON.stringify(spec.sample||{},null,2),expectedStatus:spec.selector==='QUERY'?101:200,readOnly:false};
 }else if(!i.probe||i.probe.expectedStatus===101){
  i.probe={method:'POST',body:'',expectedStatus:200,readOnly:false};
 }
}
function useModelPool(){
 const i=current.value;
 if(i.upstreamId&&!window.confirm('切换后需要重新选择模型部署的上游。确定切换吗？'))return;
 i.aiRouting={logicalModel:publicModel(i),deployments:[],sessionAffinity:{enabled:false},loadBalancing:null};
 delete i.upstreamId;delete i.upstreamPath;delete i.upstreamModel;delete i.nativeModelTargets;
}
function useSingleUpstream(){
 const i=current.value;
 if(i.aiRouting?.deployments.length&&!window.confirm('切换后会移除此草稿的模型部署设置。确定切换吗？'))return;
 delete i.aiRouting;i.upstreamId='';i.upstreamPath=chatPath;
}
function differsFromPublication(active: string | null, previouslyReleased: boolean){
 return active!==draftBase.value || (revision.value&&revision.value.state!=='RELEASED'&&
  revision.value.publicationBase==null&&!hasLocalDraftBase(revision.value)&&previouslyReleased);
}
const staleConfiguration=computed(()=>!!differsFromPublication(cap.value?.activeRevisionId??null,!!r.data.value?.previouslyReleased));
async function currentPublication(rollback=false){
 const cap=await api('/capabilities/'+id.value);
 if(!rollback&&differsFromPublication(cap.activeRevisionId??null,Boolean(cap.activeRevisionId)||!!r.data.value?.previouslyReleased))
  throw Error('当前发布版本已变化。请读取最新配置，再重新创建草稿。');
 return cap;
}
function validateDeploymentIds() {
 const pattern=/^[A-Za-z][A-Za-z0-9_-]{0,31}$/;
 for (const [index, iface] of interfaces.value.entries()) {
  const ids=(iface.aiRouting?.deployments||[]).map((deployment:any)=>deployment.deploymentId);
  const message=ids.some((value:string)=>!pattern.test(value))?'部署标识须以英文字母开头，最多 32 位，可包含字母、数字、连字符和下划线。':
   new Set(ids).size!==ids.length?'同一接口的部署标识不能重复。':'';
  if(message){selected.value=index;pane.value='base';throw Error(message)}
 }
}
async function save(){
 if(busy.value||!editable.value||!interfaces.value.length)return;
 saveError.value='';error.value='';
 const keyErrors = interfaceKeyErrors.value;
 const invalidKey = keyErrors[selected.value] ? selected.value : keyErrors.findIndex(Boolean);
 if (invalidKey >= 0) {
  interfaceKeyChecked.value = true;
  selected.value = invalidKey;
  pane.value = 'base';
  await nextTick();
  interfaceKeyInput.value?.focus();
  return;
 }
 interfaceKeyChecked.value = false;
 busy.value=true;
 const scope=id.value;
 try{
  validateDeploymentIds();
  const submitted=cloneConfiguration(interfaces.value);
  const incomplete=submitted.findIndex(iface=>!iface.path?.trim()||(!iface.aiRouting&&!iface.restMcp&&!iface.upstreamPath?.trim()));
  if(incomplete>=0){
   selected.value=incomplete;pane.value='base';
   const iface=submitted[incomplete];
   throw Error(!iface.path?.trim()?'请填写对外路径。':'请填写上游路径。');
  }
  for(const [index, iface] of submitted.entries()){
   if(iface.restMcp){
    const problem=restToolsIssue(iface.restMcp,iface.upstreamPath);
    if(problem){selected.value=index;pane.value='base';throw Error(problem);}
   }
   if(iface.nativeModelTargets){
    const targets=iface.nativeModelTargets.map((row:any)=>({model:row.model?.trim(),weight:row.weight}));
    const invalidTargets=targets.length<2||targets.length>8||targets.some((row:any)=>
     !/^[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}$/.test(row.model||'')||!Number.isInteger(row.weight)||row.weight<1||row.weight>=100)
     ||new Set(targets.map((row:any)=>row.model)).size!==targets.length;
    if(invalidTargets||targets.reduce((sum:number,row:any)=>sum+row.weight,0)!==100){
     selected.value=index;pane.value='base';throw Error('请填写 2–8 个不重复的上游模型，权重为正整数且合计为 100%。');
    }
    iface.nativeModelTargets=targets;
   }
   const model=iface.upstreamModel?.trim();
   if(model&&!/^[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}$/.test(model)){
    selected.value=index;pane.value='policies';
    throw Error('上游模型名应以字母或数字开头，可用字母、数字、点、下划线、冒号、斜线和连字符，最多 128 个字符。');
   }
   if(model)iface.upstreamModel=model;
   else delete iface.upstreamModel;
   try{
    prepareProbe(iface);
    if(!iface.restMcp&&iface.protocol!=='MCP_LEGACY_HTTP_SSE'&&iface.probe?.readOnly!==true)
     throw Error(`请为「${iface.key}」确认连通性检查使用的是安全、只读的请求。`);
   }catch(problem){selected.value=index;pane.value='base';throw problem}
  }
  const missing=submitted.findIndex(i=>i.aiRouting?(!i.aiRouting.deployments.length||i.aiRouting.deployments.some((d:any)=>!d.upstreamId)):!i.upstreamId);
  if(missing>=0){
   selected.value=missing;pane.value='base';
   throw Error(current.value.aiRouting?'请给每个模型部署选择上游服务。模型部署池需要独立 Bearer 凭据。':'请选择此接口的上游服务。');
  }
  const c=await currentPublication();
  if(scope!==id.value)return;
  const value={interfaces:submitted.map(i=>i.restMcp?{...i,probe:null}:i)};
  const updatingDraft=revision.value?.state==='DRAFT';
  const saved=updatingDraft
   ? await api(`/capabilities/${scope}/revisions/${revision.value.revisionId}`,{method:'PUT',body:value,version:revision.value.version})
   : await command(`/capabilities/${scope}/revisions`,value,c.version);
  if(scope!==id.value)return;
  if(localReadabilityBackport&&!updatingDraft&&!Object.hasOwn(saved,'publicationBase'))
   localDraftBases.set(saved.revisionId,c.activeRevisionId??null);
  revision.value=saved;
  draftBase.value=knownDraftBase(saved);
  const selectedKey=submitted[selected.value]?.key;
  interfaceIds.value=saved.configuration.interfaces.map((entry:any)=>entry.interfaceId);
  interfaces.value=cloneConfiguration(saved.configuration.interfaces).map((entry:any)=>{
   const {interfaceId,...values}=entry;
   return values;
  });
  selected.value=Math.max(0,interfaces.value.findIndex(entry=>entry.key===selectedKey));
  savedInterfaces.value=JSON.stringify(interfaces.value);
  await r.load();
  notify('接口草稿已保存。');
 }catch(e){
  if(scope!==id.value)return;
  saveError.value=errorMessage(e);
  await nextTick();saveFeedback.value?.focus();
 }finally{busy.value=false}
}
function setRevision(value:any){
 revision.value=value;
 const list=r.data.value?.revisions;
 if(!list)return;
 const row=list.items.find((item:any)=>item.revisionId===value.revisionId);
 if(row)Object.assign(row,{state:value.state,reviewState:value.reviewState,version:value.version});
 else list.items.push(value);
}
async function refreshRevision(){
 const scope=id.value,selectedRevision=revision.value?.revisionId;
 if(!selectedRevision)return;
 const fresh=await api(`/capabilities/${scope}/revisions/${selectedRevision}`);
 if(id.value===scope&&revision.value?.revisionId===selectedRevision)setRevision(fresh);
}
const exactUrlReleaseGuard = 'REQUEST_TARGET_BLOCK_RUNTIME_UNVERIFIED';
const friendlyReleaseGuards = new Set([
 'REST_MCP_TRANSITION_BLOCKED', 'REST_MCP_MULTI_SOURCE_UNVERIFIED', exactUrlReleaseGuard,
]);
async function launchAction(run:()=>Promise<void>){
 if(busy.value)return;
 busy.value=true;
 launchError.value='';
 try{await run()}catch(e){
  launchError.value=e instanceof ApiError&&(friendlyReleaseGuards.has(e.code)||['REST_MCP_RETIREMENT_WITNESS_UNCONFIGURED','REST_MCP_RETIREMENT_SCOPE_UNVERIFIED'].includes(e.code))
   ? operationReason(e.code) : errorMessage(e);
 }
 finally{busy.value=false}
}
async function validateSavedDraft(){
 if(revision.value.state==='DRAFT'){
  const saved=revision.value;
  setRevision(await command(`/capabilities/${id.value}/revisions/${saved.revisionId}/validate`,{},saved.version));
 }
}
function submitReview(){
 if(!canSubmitReview.value||launchBusy.value)return;
 return launchAction(async ()=>{
  const scope=id.value, sequence=revisionLoadSequence;
  let saved=revision.value;
  const revisionId=saved.revisionId;
  const path=`/capabilities/${scope}/revisions/${revisionId}`;
  const stillSelected=()=>scope===id.value&&sequence===revisionLoadSequence&&revision.value?.revisionId===revisionId;
  try{
   if(saved.state==='DRAFT'){
    saved=await command(path+'/validate',{},saved.version);
    if(!stillSelected())return;
    setRevision(saved);
   }
   const pending=await command(path+'/review-requests',{},saved.version);
   if(!stillSelected())return;
   setRevision(pending);
  }catch(e){
   if(!stillSelected())return;
   // A failed response does not prove the write failed. Read only; never replay a
   // mutation or switch to a different configuration after an ambiguous result.
   const fresh=await api(path).catch(()=>undefined);
   if(!stillSelected())return;
   if(!fresh)throw Error('暂时无法核对是否已提交审核。请刷新页面查看状态，再决定是否重试。');
   if(fresh.revisionId!==revisionId||JSON.stringify(fresh.configuration)!==JSON.stringify(saved.configuration))
    throw Error('该修订的配置已变化。请重新打开该修订，核对配置后再提交。');
   if(fresh.reviewState==='PENDING'){
    setRevision(fresh);
   }else if(saved.state==='DRAFT'&&fresh.state==='READY'&&fresh.reviewState==='NONE'){
    setRevision(fresh);
    throw Error('配置已经校验，尚未提交审核。请再次选择「提交首次发布审核」。');
   }else if(fresh.version!==saved.version){
    throw Error('此修订的状态已变化。请刷新页面查看最新审核状态。');
   }else throw e;
  }
  notify('首次发布审核已提交。');
 });
}
function openReview(){
 launchError.value='';reviewReason.value='';rejectingReview.value=false;approvalKey=crypto.randomUUID();reviewDialog.value=true;
}
function decideReview(approved:boolean){
 if(!isAdmin.value||revision.value?.reviewState!=='PENDING')return;
 return launchAction(async ()=>{
  const scope=id.value,saved=revision.value;
  const url=`/capabilities/${scope}/revisions/${saved.revisionId}`;
  if(approved){
   const accepted=await api(url+'/approve-and-release',{method:'POST',body:{impactAcknowledgement:true},
    version:saved.version,idem:approvalKey});
   if(scope!==id.value)return;
   reviewDialog.value=false;
   operation.value=accepted;
   await r.load();
   if(scope===id.value)void track(accepted.operationId);
  }else{
   const rejected=await command(url+'/review-decisions',{approved:false,reason:reviewReason.value.trim()},saved.version);
   if(scope!==id.value)return;
   setRevision(rejected);
   reviewDialog.value=false;
   notify('已退回修改。');
  }
 });
}
function requestRelease(mode:'release'|'unpublish'){
 if(launchBusy.value||(mode==='release'?!canPublish.value:!canUnpublish.value))return;
 return launchAction(async ()=>{
  releaseImpact.value={...await api(`/capabilities/${id.value}/impact`),mode};
 });
}
function publish(){
 if(!releaseImpact.value)return;
 return launchAction(async ()=>{
  const scope=id.value,mode=releaseImpact.value.mode;
  if(mode==='release'){
   if(!canPublish.value)return;
   await validateSavedDraft();
  }
  const current=mode==='release'?await currentPublication(revision.value.state==='RELEASED'):await api('/capabilities/'+scope);
  operation.value=await command(`/capabilities/${scope}/${mode}`,{
   revisionId:mode==='release'?revision.value.revisionId:null,
   impactAcknowledgement:true,
  },current.version);
  releaseImpact.value=undefined;
  await r.load();
  void track(operation.value.operationId);
 });
}
function requestStopRelease(){
 launchError.value='';stopReleaseDialog.value=true;
}
function stopRelease(){
 if(!canStopRelease.value)return;
 return launchAction(async ()=>{
  const scope=id.value,job=operation.value.operationId;
  const latest=await api('/capabilities/'+scope);
  if(latest.operationId!==job)throw Error('本次发布状态已变化，请刷新后重新查看。');
  const result=await command('/capability-operations/'+job+'/cancel',{},latest.version);
  if(scope!==id.value)return;
  stopReleaseDialog.value=false;
  operation.value=result;
  void track(job);
 });
}
async function track(op:string){
 stopTracking();
 const controller=new AbortController(),scope=id.value;
 trackingController=controller;tracking.value=true;
 try{
  const result=await followOperation(signal=>api('/capability-operations/'+op,{signal}),value=>{operation.value=value},controller.signal);
  if(controller.signal.aborted||scope!==id.value)return;
  if(result.state==='SUCCEEDED'&&['RELEASE','UNPUBLISH'].includes(result.kind||'')){
  announceMarketUpdate();
  if(result.kind==='RELEASE')emit('published');
 }
  await r.load();
  if(controller.signal.aborted||scope!==id.value)return;
  await refreshRevision();
  if(result.state==='SUCCEEDED')notify(operationLabel(result));
 }catch(e){
  if(!controller.signal.aborted)trackingError.value='暂时无法读取执行状态。'+errorMessage(e);
 }finally{if(trackingController===controller)tracking.value=false}
}
const gatewayState=ref<any>(),gatewayError=ref('');async function checkGateway(){gatewayError.value='';gatewayState.value=undefined;try{const requested=id.value,value=await api('/capabilities/'+requested+'/gateway-state');if(requested===id.value)gatewayState.value=value}catch(e){gatewayError.value=errorMessage(e)}}
watch(id,()=>{gatewayState.value=undefined;gatewayError.value=''});
const gatewayResourceStates:Record<string,string>={IN_SYNC:'一致',NATIVE_OVERRIDE:'市场发布已应用，仍保留网关侧调整',CHANGED:'已在网关修改',REPLACED:'同名资源已被重建',MISSING:'网关资源已移除'};
const isArchived=computed(()=>cap.value?.status==='ARCHIVED');
const editable=computed(()=>!isArchived.value&&(!revision.value||revision.value.state==='DRAFT'));
const interfaceKeyErrors = computed(() => interfaces.value.map((entry, index, entries) => {
 const key = entry.key;
 if (!key?.trim()) return '请填写接口标识。';
 if (!interfaceKeyPattern.test(key)) return '接口标识格式不正确，请按下方规则填写。';
 if (entries.some((other, otherIndex) => otherIndex !== index && other.key === key)) {
  return '本草稿已有接口使用这个标识，请换一个。';
 }
 return '';
}));
const visibleInterfaceKeyError = computed(() =>
 editable.value && (current.value?.key || interfaceKeyChecked.value) ? interfaceKeyErrors.value[selected.value] : '');
const unsaved=computed(()=>editable.value&&JSON.stringify(interfaces.value)!==savedInterfaces.value);
const needsFirstReview=computed(()=>!r.data.value?.previouslyReleased);
const waitingForReview=computed(()=>needsFirstReview.value&&revision.value?.reviewState==='PENDING');
const rejected=computed(()=>needsFirstReview.value&&revision.value?.reviewState==='REJECTED');
const releaseRunning=computed(()=>['PUBLISHING','UNPUBLISHING'].includes(cap.value?.status));
const launchOperation=computed(()=>operation.value?.operationId===cap.value?.operationId?operation.value:undefined);
const launchProgress=computed(()=>releaseProgress(launchOperation.value));
const canStopRelease=computed(()=>cap.value?.status==='PUBLISHING'&&launchOperation.value?.kind==='RELEASE'
 &&['RETRY_WAIT','BLOCKED'].includes(launchOperation.value.state));
const exactUrlReleaseBlocked=computed(()=>canStopRelease.value&&launchOperation.value?.state==='BLOCKED'
 &&launchOperation.value.phase==='PREPARE'&&launchOperation.value.errorCode===exactUrlReleaseGuard);
const launchBusy=computed(()=>busy.value||revisionLoading.value||tracking.value||!!cap.value?.operationId);
const canSubmitReview=computed(()=>needsFirstReview.value&&!isArchived.value&&!unsaved.value
 &&['DRAFT','READY'].includes(revision.value?.state)&&![ 'PENDING','APPROVED','REJECTED'].includes(revision.value?.reviewState));
const canPublish=computed(()=>!isArchived.value&&!unsaved.value&&!releaseRunning.value
 &&['DRAFT','READY','RELEASED'].includes(revision.value?.state)
 &&revision.value.revisionId!==cap.value?.activeRevisionId
 &&(!needsFirstReview.value||revision.value.reviewState==='APPROVED'));
const canUnpublish=computed(()=>cap.value?.status==='PUBLISHED'&&!!cap.value?.activeRevisionId);
const visibilityLabel=computed(()=>({PLATFORM:'平台内可见',PRIVATE:'仅管理者可见',ORGANIZATIONS:'指定组织可见'} as Record<string,string>)[cap.value?.visibility]||'');
const launchSteps=computed(()=>needsFirstReview.value||revision.value?.reviewState==='APPROVED'?['配置接口','首次审核','发布到市场']:['配置接口','发布到市场']);
const launchStatus=computed(()=>{
 const release=launchSteps.value.length-1;
 if(isArchived.value)return {step:-1,title:'已归档',text:'可以查看历史配置。'};
 if(releaseRunning.value){
  const active=launchOperation.value;
  if(['ROLLBACK_REQUESTED','ROLLING_BACK'].includes(active?.state))
   return {step:release,title:'正在停止发布',text:'配置恢复后，可以继续编辑。'};
  const stopped=active&&operationTerminal(active.state)&&active.state!=='SUCCEEDED';
  if(cap.value.status==='UNPUBLISHING')return {step:release,title:stopped?'下架受阻':'正在下架',text:'完成后，能力将从市场移除。'};
  if(exactUrlReleaseBlocked.value)return {step:release,title:'发布受阻',text:
   (cap.value.activeRevisionId?'当前线上版本不变。':'此版本尚未上线。')+'请先点「停止本次发布」，再继续编辑。'};
  if(launchProgress.value)return {step:release,...launchProgress.value};
  return {step:release,title:stopped?'发布受阻':active?.state==='RETRY_WAIT'?'正在重试发布':'正在发布',text:'完成接口和授权检查后，新版本会在市场上线。'};
 }
 if(publishedPolicy.value)return {step:release+1,title:'已在市场上线',text:`修订 ${revision.value.number} 已生效 · ${visibilityLabel.value}`};
 if(waitingForReview.value)return {step:1,title:'等待首次审核',text:'平台管理员可通过审核并开始发布检查。'};
 if(rejected.value)return {step:1,title:'审核已退回',text:'修改接口配置后，保存草稿并重新提交。'};
 if(!revision.value||unsaved.value)return {step:0,title:interfaces.value.length?'保存接口配置':'填写第一个接口',text:'保存后即可继续上线流程。'};
 if(canSubmitReview.value)return {step:1,title:'可以提交审核',text:'提交当前接口配置。管理员审核通过后即可开始发布。'};
 if(canPublish.value)return {step:release,
  title:needsFirstReview.value?'审核通过，待发布':'可以发布所选版本',
  text:needsFirstReview.value?'确认发布并通过连通性检查后，能力会出现在市场。':'确认后检查接口连通性，然后应用此版本。'};
 return {step:0,title:'版本待检查',text:'可以在版本与操作记录中查看该版本的状态。'};
});
function operationReason(code:string){
 const source = releaseSourceIssue(code);
 if(source) return source;
 const status=/^PROBE_HTTP_(\d{3})$/.exec(code)?.[1];
 if(status){
  const hints:Record<string,string>={
   '401':'请核对上游凭据。透传接入可登记上游签发的联调 Key，用于发布检查。',
   '403':'请核对上游域名、凭据和访问权限。',
   '404':'请核对接口的上游路径。',
  };
  return '上线检查收到 HTTP '+status+'。'+(hints[status]||'请核对预检请求和期望状态。');
 }
 const messages:Record<string,string>={
  RELEASE_ROUTE_PENDING:'上线检查仍未确认路由生效。请管理员核对发布配置。',
  AUTH_NOT_EFFECTIVE:'网关尚未确认拦截未授权的请求。请管理员检查接口的授权规则。',
  PROBE_KEY_STILL_ACTIVE:'仍未确认联调授权已撤销。请管理员检查授权配置。确认前不会完成本次发布。',
  ROUTE_NOT_EFFECTIVE:'上线检查尚未确认生效版本。',
  PROBE_UNAVAILABLE:'暂时无法完成接口连通性检查。',
  NATIVE_UNAVAILABLE:'暂时无法读取网关配置。请管理员检查网关连接。',
  NATIVE_DRIFT:'运行中的配置已变化，需要管理员核对。',
  ROLLBACK_NATIVE_CONFLICT:'回退时发现网关配置已变化，系统已停止回退，没有覆盖冲突的配置。请联系管理员核对。',
  REST_MCP_RETIREMENT_WITNESS_UNCONFIGURED:'平台还没配置下架检查，无法确认入口已关闭。请联系部署管理员完成配置后再试。',
  REST_MCP_RETIREMENT_SCOPE_UNVERIFIED:'入口使用特殊匹配条件，平台无法确认所有网关都已关闭。请联系管理员。',
  REST_MCP_MULTI_SOURCE_UNVERIFIED:'此版本的工具使用不同的上游服务，暂不能发布。草稿可保留，已上线版本不受影响。',
  REST_MCP_TRANSITION_BLOCKED:'这个版本改变了已上线 MCP 接口的工具路径设置，不能直接替换。当前上线版本不变。要使用新设置，请新增接口，并填写不同的对外路径；要保留原入口，请沿用原设置。',
  [exactUrlReleaseGuard]:'平台暂不能发布只使用「URL 精确匹配」的屏蔽规则。可以保留配置，等平台支持后再发布。不要添加无关的「URL 包含」条件，以免误拦其他请求。',
  PATH_CONFLICT:'该路径已被其他能力占用。',
 };
 return messages[code]||'平台处理此操作时遇到错误。';
}
const activePolicy=computed(()=>{
 const id=interfaceIds.value[selected.value];
 return id?r.data.value?.activeRevision?.configuration?.interfaces?.find((i:any)=>i.interfaceId===id):undefined;
});
const publishedPolicy=computed(()=>!!revision.value&&revision.value.revisionId===r.data.value?.cap.activeRevisionId);
const activeRouteTarget=computed(()=>{
  const iface=activePolicy.value;
  if(!iface) return '';
  return iface.nativeAiProvider?'ai-route-market-model-'+iface.interfaceId.replace(/^interface-/,'').replaceAll('-','')+'.internal':'platform-route-'+iface.interfaceId.replaceAll('-','');
});
const matchSummary=computed(()=>{
 const match=activePolicy.value?.operation;
 if(!match?.jsonField||!match.jsonValue)return '';
 const source=match.source==='QUERY'?'查询参数':match.source==='MULTIPART'?'表单字段':'请求正文';
 return `${match.method||'POST'} · ${source} · ${match.jsonField} = ${match.jsonValue}`;
});
const mappingSummary=computed(()=>{
 const iface=activePolicy.value||current.value,model=iface?.upstreamModel?.trim(),name=publicModel(iface);
 if(iface?.nativeModelTargets?.length)return `${name} → ${iface.nativeModelTargets.map((row:any)=>`${row.model} (${row.weight}%)`).join(' / ')}`;
 return model&&name&&model!==name?`${name} → ${model}`:'';
});
const pluginEditor=ref<InstanceType<typeof PolicyEditor>>();
const pluginDirectory=ref<InstanceType<typeof GatewayConfigurations>>();
const pluginTitle=ref('');
const pluginBusy=ref(false);
const mappingOpen=ref(false),mappingValue=ref(''),mappingVersion=ref<string>(),mappingError=ref('');
const pluginBlocked=computed(()=>launchBusy.value||waitingForReview.value||isArchived.value||pluginBusy.value);
const draftPluginFields=computed(()=>{
 if(activePolicy.value||!editable.value)return undefined;
 return Object.fromEntries([
  ...policies.filter(p=>p.key!=='restMcp'&&applicable(p,current.value?.protocol)).map(p=>[p.key,{configured:Boolean(current.value?.[p.key])}]),
  ...(editUpstreamModel.value&&!current.value?.nativeModelTargets?[['upstreamModel',{configured:Boolean(current.value?.upstreamModel)}]]:[]),
 ]);
});
function selectedPluginPath(name:string){
 return '/platform/gateway/configurations/capability-plugins/'+encodeURIComponent(name)+'/policy?'+query({capability:id.value,iface:activePolicy.value?.interfaceId});
}
async function savePlugin(path:string,version:string,body:unknown){
 const capability=id.value,target=chosenInterface(),original=revision.value?.revisionId;
 const wasPublished=publishedPolicy.value;
 pluginBusy.value=true;
 try{
  await finishRuleMutation(await command(path,body,version,'PUT'));
  if(id.value!==capability)return;
  await r.load();
  const active=r.data.value?.cap?.activeRevisionId;
  if(active&&active!==original&&wasPublished&&revision.value?.revisionId===original&&!unsaved.value)await openRevision(active,target);
  await pluginDirectory.value?.load();
 }finally{pluginBusy.value=false;}
}
const livePluginName=ref('');
const livePlugin:LiveGovernance={entries:{},extraRules:[],openExtra:()=>{},async load(field){
 const path=selectedPluginPath(livePluginName.value);
 const view=await api(path);
 return {configuration:view.configuration,enabled:view.configuration!=null,probe:view.probe,
  save:next=>savePlugin(path,view.configurationVersion,{configuration:next[field]??null,
   ...(field==='staticResponse'&&next[field]?{probeExpectedStatus:next.probe?.expectedStatus}:{})})};
}};
let pluginSelection=0;
async function openPlugin(row:{name:string;policyField:string;title:string}){
 if(pluginBlocked.value)return;
 const generation=++pluginSelection;
 pluginTitle.value=row.title;
 livePluginName.value=row.name;
 if(row.policyField!=='upstreamModel'){
  await nextTick();if(generation===pluginSelection)void pluginEditor.value?.open(row.policyField);return;
 }
 mappingError.value='';mappingVersion.value=undefined;
 if(!activePolicy.value){mappingValue.value=current.value?.upstreamModel||'';mappingOpen.value=true;return;}
 pluginBusy.value=true;
 try{
  const view=await api(selectedPluginPath(row.name));
  if(generation!==pluginSelection)return;
  mappingVersion.value=view.configurationVersion;
  mappingValue.value=view.configuration||'';mappingOpen.value=true;
 }catch(e){if(generation===pluginSelection)notify(errorMessage(e));}
 finally{pluginBusy.value=false;}
}
async function applyMapping(){
 if(pluginBlocked.value)return;
 const value=mappingValue.value.trim();
 try{
  if(activePolicy.value&&mappingVersion.value)await savePlugin(selectedPluginPath('platform-upstream-model'),mappingVersion.value,{configuration:value||null});
  else if(!activePolicy.value&&editable.value){if(value)current.value.upstreamModel=value;else delete current.value.upstreamModel;}
  else return;
  mappingOpen.value=false;
  if(activePolicy.value)notify('插件已保存。');
 }catch(e){mappingError.value=errorMessage(e);}
}
watch([id,selected,pane],()=>{pluginSelection++;mappingOpen.value=false;});
function warnBeforeUnload(event:BeforeUnloadEvent){
 if(!unsaved.value)return;
 event.preventDefault();
 event.returnValue='';
}
defineExpose({canNavigate:()=>!busy.value&&discardDraftChanges(), discardDraftChanges});
watch([unsaved,busy],([dirty,saving])=>emit('state',{dirty,busy:saving}),{immediate:true,flush:'sync'});
let stopRefresh=()=>{};
onMounted(()=>{
 window.addEventListener('beforeunload',warnBeforeUnload);
 stopRefresh=refreshOnReturn(document,window,async ()=>{
  if(waitingForReview.value){await refreshRevision();return}
  const previous=revision.value?.revisionId;
  const target=chosenInterface();
  await r.load();
  const currentId=r.data.value?.cap?.activeRevisionId;
  if(currentId&&previous!==currentId){
   await openRevision(currentId,target);
  }
 },()=>!!id.value&&(publishedPolicy.value||waitingForReview.value)&&!busy.value&&!revisionLoading.value&&!tracking.value&&!document.querySelector('[role="dialog"]'));
});
onUnmounted(()=>{stopRefresh();window.removeEventListener('beforeunload',warnBeforeUnload)});


</script>
<template>
<div v-if="!id" class="head">
  <div><h1>能力管理</h1><p class="muted">维护接口、发布版本和使用授权</p></div>
  <button class="primary" @click="showCreate=true;newName='';error=''">接入新能力</button>
</div>
<div v-else class="manage-heading">
  <RouterLink v-if="!native" to="/manage" class="manage-back">返回能力列表</RouterLink>
  <div class="manage-title">
    <h1>{{cap?.name||'管理能力'}}</h1>
    <button v-if="!native&&canRename" type="button" :disabled="launchBusy||renameSaving" @click="openRename">修改名称</button>
  </div>
  <p v-if="cap" class="manage-meta">
    <span>{{capabilityConnectionTypes[cap.type as keyof typeof capabilityConnectionTypes]||'能力接口'}}</span>
    <span v-if="visibilityLabel">{{visibilityLabel}}</span>
  </p>
</div>
<RemoteState :loading="r.loading.value" :error="r.error.value" @retry="retryEntry"><section v-if="!id" class="panel table-wrap"><div class="capability-filter"><span class="small muted">管理你提供或有权维护的能力</span><div class="toolbar"><input v-model="search" aria-label="搜索能力" maxlength="100" placeholder="搜索能力名称" @keydown.enter.prevent="searchCapabilities"><button @click="searchCapabilities">搜索</button></div><label class="check"><input v-model="includeArchived" type="checkbox">显示已归档能力</label></div><div v-if="r.data.value.marketOnly" class="notice warn" role="status">Higress 目录暂时不可用，目前只显示市场管理的能力。 <button type="button" @click="retryEntry">重试完整列表</button></div><table><thead><tr><th>能力</th><th>类型</th><th>状态</th><th>操作</th></tr></thead><tbody><tr v-for="c in managedCapabilities" :key="c.capabilityId"><td>{{c.name}}</td><td>{{({MODEL:'模型服务',HTTP:'HTTP服务',MCP:'MCP工具'} as any)[c.type]||c.type}}</td><td><Status :value="c.status"/></td><td><RouterLink :to="'/manage/'+c.capabilityId">管理能力</RouterLink></td></tr></tbody></table><p v-if="!managedCapabilities.length" class="empty">当前筛选范围内没有能力，可以更换关键词或接入新服务。</p><button v-if="r.data.value.hasMore" :disabled="loadingMore" @click="loadMore('capabilities')">{{loadingMore?'正在加载…':'加载更多能力'}}</button></section><template v-else-if="(r.data.value as any)?.cap"><AdminManagedCapability v-if="(r.data.value as any).cap.managementMode==='EDIT_CONFIGURATION'" :cap="(r.data.value as any).cap" @saved="r.load"/><template v-else><div class="launch-layout">
  <div class="manage-work">
    <p v-if="revisionLoading" role="status" class="notice">正在读取接口配置…</p>
    <section v-else-if="missingLinkedInterface" class="panel">
      <p role="alert">所选版本中没有此链接对应的接口。{{native?'请关闭窗口，从 Higress 列表重新打开。':'请选择包含该接口的版本，或查看此版本的其他接口。'}}</p>
      <button v-if="!native&&interfaces.length" type="button" @click="missingLinkedInterface=false">查看此版本的其他接口</button>
    </section>
    <template v-else-if="interfaces.length">
      <div class="interface-heading">
        <div class="interface-selection">
          <label for="manage-interface">当前接口 <span v-if="interfaces.length>1">· {{ selected+1 }} / {{ interfaces.length }}</span></label>
          <select id="manage-interface" v-model.number="selected" aria-label="选择能力接口" :disabled="busy" @change="interfaceKeyChecked=false">
            <option v-for="(i,n) in interfaces" :key="n" :value="n">{{ interfaceChoiceLabel({...i, logicalModel:publicModel(i)}, n) }}</option>
          </select>
        </div>
        <div v-if="editable&&!native" class="interface-actions">
          <button type="button" :disabled="busy||interfaces.length>=16" @click="addInterface">增加接口</button>
          <button v-if="interfaces.length>1" type="button" class="remove-interface" :disabled="busy" @click="removeInterface">移除此接口</button>
        </div>
        <button v-else-if="!editable&&!waitingForReview&&!rejected&&!isArchived&&!releaseRunning&&pane==='base'" type="button" class="primary" @click="newDraft" :disabled="launchBusy">编辑接口</button>
      </div>
      <div class="tabs interface-tabs">
        <button :class="{active:pane==='base'}" @click="pane='base'">接口与上游</button>
        <button :class="{active:pane==='policies'||native&&pane==='applications'}" @click="pane='policies'">接口治理</button>
        <button v-if="!native" :class="{active:pane==='grants'}" @click="pane='grants'">使用授权</button>
        <button v-if="!native" :class="{active:pane==='capture'}" @click="pane='capture'">调用记录</button>
        <button v-if="!native&&cap.type==='MODEL'" :class="{active:pane==='pricing'}" @click="pane='pricing'">价格版本</button>
      </div>
<section v-if="editable" class="panel draft-toolbar" aria-label="接口草稿">
  <div class="draft-toolbar-row">
    <p role="status"><span v-if="interfaces.length>1">{{interfaces.length}} 个接口 · </span>{{unsaved ? '有未保存的修改' : revision ? '接口草稿已保存 · 修订 '+revision.number : '尚未保存接口草稿'}}</p>
    <button type="button" class="primary" :disabled="busy||tracking||!unsaved" @click="save">{{ interfaces.length>1 ? '保存全部接口草稿' : '保存草稿' }}</button>
  </div>
  <p v-if="saveError" ref="saveFeedback" tabindex="-1" role="alert" class="error">保存失败。{{saveError}}</p>
</section>
<PublishedGatewayMeaning v-if="native && activeRouteTarget && (pane==='base'||pane==='policies')" :route="activeRouteTarget" :revision="r.data.value?.cap?.activeRevisionId" />
<section v-if="pane==='base'" class="panel interface-editor" aria-label="接口与上游"><fieldset :disabled="!editable||busy"><div class="grid two"><div class="interface-key-field">
  <label class="field">接口标识
    <input ref="interfaceKeyInput" v-model="current.key" required
      :placeholder="current.protocol === 'MODEL' ? '例如 qwen38-27b' : '例如 order-query'"
      :aria-invalid="visibleInterfaceKeyError ? true : undefined"
      :aria-describedby="visibleInterfaceKeyError ? 'interface-key-error interface-key-hint' : editable ? 'interface-key-hint' : undefined">
  </label>
  <p v-if="visibleInterfaceKeyError" id="interface-key-error" class="small error" role="status">{{visibleInterfaceKeyError}}</p>
  <p v-if="editable" id="interface-key-hint" class="small muted">以英文字母开头，最多 64 个字符，可用字母、数字、点号、连字符和下划线。</p>
</div><label class="field">对外路径<input v-model="current.path" required placeholder="/业务路径"></label></div><label class="field">接口协议<select v-model="current.protocol" @change="changeProtocol"><option v-for="contract in protocolChoices" :key="contract.code" :value="contract.code">{{contract.label}}</option></select></label><label v-if="operationScopesSupported&&((current.protocol==='MODEL'&&!legacyModelPath)||currentContract?.fixed)" class="field">
  调用模型名
  <input :value="publicModel(current)" @input="setModel(($event.target as HTMLInputElement).value)" placeholder="例如 qwen38-27b" maxlength="128" required>
  <small>{{currentContract?.method}} {{currentContract?.path}} · 每次调用使用此模型名，分别申请授权。</small>
</label>
<div v-if="operationScopesSupported&&(current.protocol==='HTTP'||current.protocol==='OCR')" class="authorization-scope">
  <label class="field">授权范围<select :value="authorizationScope(current)" @change="setAuthorizationScope(($event.target as HTMLSelectElement).value)">
    <option value="path">整个路径</option><option value="method">指定请求方法</option><option value="field">指定 JSON 字段值</option>
  </select><small>同一路径上的不同请求操作可以分别发布、分别授权。</small></label>
  <label v-if="current.operation" class="field">调用方法<select v-model="current.operation.method">
    <option v-for="method in methods" :key="method">{{method}}</option>
  </select></label>
  <div v-if="current.operation?.jsonField!=null" class="grid two operation-field">
    <label class="field">JSON 字段名<input v-model="current.operation.jsonField" placeholder="例如 action" maxlength="64" required></label>
    <label class="field">字段值<input v-model="current.operation.jsonValue" placeholder="例如 query" maxlength="128" required></label>
  </div>
</div>
<template v-if="current.protocol==='MODEL'">
  <div class="model-connection">
    <div>
      <h3>{{current.aiRouting?'模型部署池':'单上游转发'}}</h3>
      <p class="small muted">{{current.aiRouting?'可映射模型名或调度多个部署。上游需要独立 Bearer 凭据。':'选择已登记的服务，沿用该服务的鉴权设置。'}}</p>
    </div>
    <button v-if="editable&&!current.aiRouting" type="button" @click="useModelPool">配置模型部署池</button>
    <button v-else-if="editable" type="button" @click="useSingleUpstream">改用单上游转发</button>
  </div>
  <template v-if="current.aiRouting"><div v-for="(d,n) in current.aiRouting.deployments" :key="n" class="panel"><div class="grid two"><label class="field">部署标识<input v-model="d.deploymentId" aria-label="部署标识" :aria-describedby="'deployment-id-help-'+n" maxlength="32" placeholder="例如 primary" required><small class="muted" :id="'deployment-id-help-'+n">以英文字母开头，最多 32 位。</small></label><label class="field">上游模型名称<input v-model="d.upstreamModel" required></label><UpstreamSelect v-model="d.upstreamId" label="复用服务资源" :disabled="!editable" service-kind="http" require-fixed-credential required/><label class="field">上游接口路径<input v-model="d.upstreamPath" required></label><label class="field">权重<input v-model.number="d.weight" type="number" min="1" max="100"></label></div><button @click="current.aiRouting.primaryDeploymentId===d.deploymentId&&(current.aiRouting.primaryDeploymentId=null);current.aiRouting.deployments.splice(n,1)">移除此部署</button></div><button @click="current.aiRouting.deployments.push({deploymentId:'',upstreamId:'',upstreamPath:'/v1/chat/completions',upstreamModel:'',weight:100})">添加上游部署</button><label class="field">主部署<select aria-label="主部署" :value="current.aiRouting.primaryDeploymentId||''" :disabled="!!current.aiRouting.loadBalancing" @change="current.aiRouting.primaryDeploymentId=($event.target as HTMLSelectElement).value||null"><option value="">按权重分配</option><option v-for="d in current.aiRouting.deployments.filter((x:any)=>x.deploymentId)" :key="d.deploymentId" :value="d.deploymentId">{{d.deploymentId}} · {{d.upstreamModel}}</option></select><small>指定主部署后，后续调用可切换到备用部署。主部署故障时，当前请求直接返回失败。</small></label><label class="check"><input v-if="current.aiRouting.sessionAffinity" v-model="current.aiRouting.sessionAffinity.enabled" type="checkbox"><button v-else @click="current.aiRouting.sessionAffinity={enabled:true}">启用</button> 会话亲和</label><p v-if="current.aiRouting.sessionAffinity?.enabled" class="small muted">同一会话的请求使用相同的 <code>X-Platform-Session-Id</code>，网关会尽量分配到同一个部署。</p><label class="check"><input type="checkbox" :disabled="!!current.aiRouting.primaryDeploymentId" :checked="!!current.aiRouting.loadBalancing" @change="current.aiRouting.loadBalancing=($event.target as HTMLInputElement).checked?{strategy:'LEAST_BUSY'}:null"> 空闲优先调度</label><p class="small muted">同一MaaS地址可传不同model；不承诺控制MaaS内部物理实例或KV命中，本次失败不自动重试。</p></template></template><div v-if="!current.aiRouting" class="grid two"><UpstreamSelect :model-value="current.upstreamId" @update:model-value="changeUpstream" :label="current.restMcp ? '接口默认上游服务' : '上游服务'" :service-kind="modelProviderProtocol ? 'model' : 'http'" :disabled="!editable" required @resolved="resolveUpstream"/>
<label v-if="!current.restMcp" class="field">上游路径
 <input v-model="current.upstreamPath" :readonly="!!providerUpstream && !editableAiPath" required>
 <small v-if="providerUpstream && editableAiPath">实际发给上游服务的路径，与对外路径独立。<template v-if="resolvedProviderPath"> 默认建议：<code>{{resolvedProviderPath}}</code>。</template></small>
 <small v-else-if="providerUpstream && !modelProviderProtocol">当前协议需要普通 HTTP 服务，请重新选择。</small>
 <small v-else-if="providerUpstream && !resolvedProviderPath">此提供者的地址与接口协议不匹配。</small>
 <small v-else-if="providerUpstream">发布后可在 Higress 的「AI 网关管理 → AI 路由管理」查看；上游由所选 AI 服务提供者管理。</small>
</label></div>
<div v-if="splitSupported || current.nativeModelTargets" class="panel">
 <h3>同一上游服务内按模型分流</h3>
 <label v-if="editable" class="check"><input type="checkbox" :checked="!!current.nativeModelTargets"
  @change="setModelSplit(($event.target as HTMLInputElement).checked)"> 启用上游模型分流</label>
 <template v-if="current.nativeModelTargets">
  <p class="small muted">对外仍使用 <code>{{publicModel(current)||'对外模型名'}}</code>。Higress 按权重为每个请求选择一个上游模型，沿用所选服务的地址和鉴权。</p>
  <div v-for="(row,index) in splitTargets" :key="index" class="grid two">
   <label class="field">上游模型 {{index+1}}<input v-model="row.model" maxlength="128" required></label>
   <div><label class="field">权重 {{index+1}}（%）<input v-model.number="row.weight" type="number" min="1" max="99" required></label>
    <button v-if="editable && current.nativeModelTargets.length>2" type="button" @click="current.nativeModelTargets.splice(index,1)">移除此模型</button></div>
  </div>
  <p class="small" :role="splitWeight!==100?'status':undefined">权重合计：{{splitWeight}}%</p>
  <button v-if="editable && current.nativeModelTargets.length<8" type="button" @click="addModelTarget">添加上游模型</button>
 </template>
</div>
<RestMcpTools v-if="current.protocol==='MCP_STREAMABLE_HTTP'" :key="selected" :config="current.restMcp"
  :upstream-path="current.upstreamPath" :default-upstream-id="current.upstreamId"
  :default-upstream-name="selectedUpstream?.upstreamId === current.upstreamId ? selectedUpstream?.name : undefined" :readonly="!editable" @change="changeRestMode"/>
<RouterLink v-if="!native" to="/upstreams" target="_blank" rel="noopener">在新标签页管理上游服务</RouterLink><ChatThinkingFields v-if="current.protocol==='MODEL'" :key="(revision?.revisionId || 'new') + ':' + selected"
  :model-value="current.chatThinking" :readonly="!editable" @update:model-value="current.chatThinking=$event"/>
<details class="probe-settings" :open="editable || undefined"><summary>发布前连通性检查</summary><p class="small muted">发布时，平台按服务的鉴权方式检查连通性。透传接入的联调 Key 会在平台验权后原样转给上游。</p><p v-if="current.restMcp" class="notice">此接口使用 MCP 初始化请求自动预检。</p><template v-else><div class="grid two"><label class="field">预检方法
  <select v-if="!current.operation&&!currentContract?.fixed" v-model="current.probe.method"><option>POST</option><option>GET</option></select>
  <input v-else :value="current.operation?.method||currentContract?.method" readonly>
</label>
<label class="field">期望状态
  <input v-if="currentContract?.selector==='QUERY'" value="101" readonly>
  <input v-else v-model.number="current.probe.expectedStatus" :disabled="!!current.staticResponse" type="number" min="200" max="299">
</label></div>
<label v-if="currentContract?.selector!=='QUERY'" class="field">预检请求 JSON
  <textarea v-model="current.probe.body" :placeholder="current.operation?.jsonField?'保存时自动填入已绑定字段':current.protocol==='MODEL'?'填写包含实际 model 的请求示例':'没有请求体时可留空'"></textarea>
</label><label class="check"><input v-model="current.probe.readOnly" type="checkbox"> 我已确认这是安全、只读、可重复的预检请求</label></template></details></fieldset></section><section v-if="pane==='policies'" class="panel"><GatewayConfigurations ref="pluginDirectory" :key="id+'/'+(activePolicy?.interfaceId||'')" :routes="[]"
  initial-kind="plugins" :capability-plugins="{capability:id,iface:activePolicy?.interfaceId,matchSummary,mappingSummary,busy:pluginBlocked,draftFields:draftPluginFields}"
  @edit-policy="openPlugin" />
<Modal v-if="mappingOpen" title="上游模型映射" :dismissible="!pluginBusy" @close="mappingOpen=false">
  <form id="route-upstream-model-mapping" @submit.prevent="applyMapping">
    <p>转发时替换请求中的模型名；调用模型名和授权不变。</p>
    <label class="field">上游模型名
      <input v-model="mappingValue" :placeholder="publicModel(activePolicy||current) || '留空沿用调用模型名'" maxlength="128" aria-describedby="upstream-model-help" :disabled="pluginBusy">
      <small id="upstream-model-help">留空或填写相同名称时不启用映射。<template v-if="!activePolicy">首发后生效。</template></small>
    </label>
    <p v-if="mappingError" role="alert">{{mappingError}}</p>
  </form>
  <template #footer><button type="button" :disabled="pluginBusy" @click="mappingOpen=false">取消</button><button type="submit" form="route-upstream-model-mapping" class="primary" :disabled="pluginBlocked">{{pluginBusy?'正在保存…':activePolicy?'保存':'应用到草稿'}}</button></template>
</Modal>
<PolicyEditor ref="pluginEditor" :key="selected" plugin-dialog :plugin-title="pluginTitle" :model-value="activePolicy||current"
  :protocol="(activePolicy||current).protocol" :live="activePolicy?livePlugin:undefined" :omit-keys="['restMcp']"
  :readonly="!activePolicy&&!editable" @update:model-value="interfaces[selected]=$event" />
<button v-if="native" type="button" @click="pane='applications'">应用调用额度与速率</button>
</section><section v-if="pane==='grants'" class="panel">
  <h2>使用授权</h2>
  <p>{{activeRouteTarget?'使用方申请此接口后，审批通过即可用应用 Key 调用。授权范围以选中的接口和应用为准。':'发布接口后，使用方可申请调用权限。'}}</p>
  <button type="button" @click="pane='applications'">应用调用额度与速率</button>
  <RouterLink v-if="activeRouteTarget" class="button" :to="{path:'/reviews',query:{kind:'usage'}}">查看使用申请</RouterLink>
</section><CapabilityCapture v-if="pane==='capture'" :capability-id="id"/><button v-if="pane==='applications'" type="button" @click="pane=native?'policies':'grants'">返回</button><ApplicationLimits v-if="pane==='applications'" :key="current.key" :capability-id="id" :interface-key="current.key" :model-value="current" :readonly="!editable" @update:model-value="interfaces[selected]=$event"/><PriceEditor v-if="pane==='pricing'" :capability-id="id"/></template>    <section v-else class="panel first-interface">
      <h2>添加能力接口</h2>
      <p class="muted">填写调用路径和上游服务，保存后即可继续上线。</p>
      <button v-if="!isArchived" class="primary" @click="addInterface">创建第一个接口</button>
    </section>
  </div>
  <div class="launch-side" role="complementary" aria-label="上线进度">
    <section class="launch-card">
      <div class="launch-heading"><h2>上线进度</h2><span v-if="revision">修订 {{revision.number}}</span></div>
      <ol class="launch-steps">
        <li v-for="(step,index) in launchSteps" :key="step"
            :class="{done:index<launchStatus.step,current:index===launchStatus.step}"
            :aria-current="index===launchStatus.step?'step':undefined">
          <span aria-hidden="true">{{index<launchStatus.step?'✓':index+1}}</span>{{step}}
        </li>
      </ol>
      <div class="launch-action">
        <div role="status">
          <h3>{{launchStatus.title}}</h3>
          <p>{{launchStatus.text}}</p>
        </div>
        <p v-if="cap.activeRevisionId&&!publishedPolicy" class="live-version">当前生效 {{activeVersionLabel}}</p>
        <p v-if="launchError&&!reviewDialog&&!releaseImpact&&!stopReleaseDialog" class="error" role="alert">{{launchError}}</p>
        <p v-if="releaseRunning&&launchOperation?.errorCode&&!launchProgress" class="launch-warning" role="alert">
          {{operationReason(launchOperation.errorCode)}} <small v-if="!friendlyReleaseGuards.has(launchOperation.errorCode)">{{launchOperation.errorCode}}</small>
        </p>
        <p v-if="trackingError" class="error" role="alert">{{trackingError}}</p>
        <p v-if="!releaseRunning&&cap.operationId" class="small muted">正在应用其他配置。</p>
        <button v-if="releaseRunning&&!tracking&&cap.operationId" type="button" @click="track(cap.operationId)">刷新发布状态</button>
        <RouterLink v-else-if="!native&&publishedPolicy&&!releaseRunning" class="button launch-market-link" :to="'/capabilities/'+id">查看市场详情</RouterLink>
        <button v-else-if="waitingForReview&&isAdmin&&!releaseRunning" type="button" class="primary" :disabled="launchBusy" @click="openReview">审核此版本</button>
        <button v-else-if="waitingForReview&&!releaseRunning" type="button" :disabled="busy" @click="launchAction(refreshRevision)">刷新审核状态</button>
        <button v-else-if="rejected&&!releaseRunning" type="button" class="primary" :disabled="launchBusy" @click="newDraft">修改接口配置</button>
        <button v-else-if="canSubmitReview&&!releaseRunning" type="button" class="primary" :disabled="launchBusy" @click="submitReview">提交首次发布审核</button>
        <button v-else-if="canPublish" type="button" class="primary" :disabled="launchBusy" @click="requestRelease('release')">{{cap.activeRevisionId&&revision.state==='RELEASED'?'回滚到此版本':cap.activeRevisionId?'发布更新':'发布到市场'}}</button>
        <button v-if="canStopRelease" type="button" class="stop-release" :disabled="busy" @click="requestStopRelease">停止本次发布</button>
      </div>
    </section>
    <details class="version-history" :open="versionHistoryOpen" @toggle="syncVersionHistory">
      <summary>版本与操作记录</summary>
      <div class="version-body">
        <label v-if="r.data.value.revisions.items.length" class="field version-select">
          查看版本
          <select aria-label="选择修订" :disabled="busy||revisionLoading" :value="revision?.revisionId||''" @change="chooseRevision">
            <option value="" disabled>选择已保存版本</option>
            <option v-for="v in r.data.value.revisions.items" :key="v.revisionId" :value="v.revisionId">修订 {{v.number}} · {{stateLabel(v.state)}}{{v.reviewState&&v.reviewState!=='NONE'?' · '+stateLabel(v.reviewState):''}}</option>
          </select>
        </label>
        <button v-if="r.data.value.revisions.hasMore" type="button" :disabled="loadingMore" @click="loadMore('revisions')">加载更早版本</button>
        <button v-if="!isArchived" ref="readCurrentButton" type="button" :disabled="launchBusy" @click="loadCurrentConfiguration">读取最新生效配置</button>
        <button v-if="revision&&!staleConfiguration&&!isArchived&&!missingLinkedInterface" type="button" :disabled="launchBusy||unsaved" @click="newDraft">从此版本创建草稿</button>
        <div v-if="operation" class="version-operation" role="status">
          <p>{{operationLabel(operation)}}</p>
          <p v-if="isWaitingForGatewayConfig(operation)" class="small muted">{{releaseProgress(operation)?.text}}</p>
          <p v-else-if="retirementProgress(operation)" class="small muted">{{retirementProgress(operation)?.text}}</p>
          <p v-else-if="operation.errorCode" class="small muted">{{operationReason(operation.errorCode)}} <small v-if="!friendlyReleaseGuards.has(operation.errorCode)">{{operation.errorCode}}</small></p>
          <button v-if="!tracking&&!operationTerminal(operation.state)&&!releaseRunning" type="button" @click="track(operation.operationId)">继续跟踪状态</button>
        </div>
        <p v-if="operationHistory.loading.value" class="small muted" role="status">正在读取操作记录…</p>
        <div v-else-if="operationHistory.error.value" class="notice warn" role="alert">{{operationHistory.error.value}} <button type="button" @click="operationHistory.load">重新读取操作记录</button></div>
        <div v-for="op in operationHistory.data.value?.items" :key="op.operationId" class="version-operation">
          <p>{{operationLabel(op)}}</p>
          <button type="button" :disabled="(releaseRunning&&cap.operationId!==op.operationId)||(tracking&&operation?.operationId===op.operationId)" @click="track(op.operationId)">查看结果</button>
        </div>
        <button v-if="operationHistory.data.value?.hasMore" type="button" :disabled="loadingMore" @click="loadMore('operations')">加载更早操作</button>
        <button v-if="!native&&canUnpublish" type="button" class="danger unpublish-button" :disabled="launchBusy||unsaved" @click="requestRelease('unpublish')">下架能力</button>
      </div>
    </details>
  </div>
</div>
</template>
</template>
</RemoteState>
<Modal v-if="renameOpen" title="修改名称" @close="!renameSaving&&(renameOpen=false)">
  <form id="rename-capability" @submit.prevent="saveName">
    <label class="field">能力名称
      <input ref="renameInput" v-model="renameName" required maxlength="100" :disabled="renameSaving">
    </label>
    <p v-if="renameError" class="error" role="alert">{{renameError}}</p>
  </form>
  <template #footer>
    <div class="actions">
      <button type="button" :disabled="renameSaving" @click="renameOpen=false">取消</button>
      <button type="submit" form="rename-capability" class="primary"
        :disabled="renameSaving||!renameName.trim()||renameName.trim()===cap?.name">{{renameSaving?'保存中…':'保存名称'}}</button>
    </div>
  </template>
</Modal>
<p class="error" role="alert">{{error}}</p><Modal v-if="showCreate" title="接入新能力" @close="showCreate=false"><form @submit.prevent="create"><label class="field">能力名称<input v-model="newName" required maxlength="100"></label><label class="field">接入类型
  <select v-model="newType" aria-label="接入类型" aria-describedby="capability-type-help">
    <option v-for="(label, type) in capabilityConnectionTypes" :key="type" :value="type">{{ label }}</option>
  </select>
  <small v-if="newType==='HTTP'" id="capability-type-help" class="muted">OCR、工作流和通用 API 都在这里接入。按实际接口填写地址、请求和试用设置。</small>
  <small v-else-if="newType==='MODEL'" id="capability-type-help" class="muted">接入推理接口，可配置逻辑模型与模型部署。</small>
  <small v-else id="capability-type-help" class="muted">接入 MCP 服务，也可以将 HTTP 接口发布为工具。</small>
</label><label class="field">可见范围<select v-model="visibility"><option value="PLATFORM">平台内可见</option><option value="PRIVATE">仅管理者可见</option></select></label><p class="error">{{error}}</p><button class="primary" :disabled="busy">创建能力</button></form></Modal><Modal v-if="reviewDialog" title="审核首次发布" @close="!busy&&(reviewDialog=false)">
  <p class="dialog-context"><strong>{{cap?.name}}</strong><span>修订 {{revision?.number}} · {{visibilityLabel}}</span></p>
  <ul class="release-interfaces"><li v-for="item in interfaces" :key="item.key"><strong>{{item.key}}</strong> <code>{{item.path}}</code></li></ul>
  <template v-if="rejectingReview">
    <label class="field">退回原因<textarea v-model="reviewReason" maxlength="1000"></textarea></label>
  </template>
  <p v-else class="muted">确认后通过审核并开始上线检查。检查通过后，该版本按当前可见范围发布到市场。</p>
  <p v-if="launchError" class="error" role="alert">{{launchError}}</p>
  <template #footer>
    <div class="actions" v-if="rejectingReview">
      <button type="button" :disabled="busy" @click="rejectingReview=false;launchError=''">返回审核</button>
      <button type="button" class="danger" :disabled="busy||!reviewReason.trim()" @click="decideReview(false)">确认退回</button>
    </div>
    <div class="actions" v-else>
      <button type="button" :disabled="busy" @click="rejectingReview=true;launchError=''">退回修改</button>
      <button type="button" class="primary" :disabled="busy" @click="decideReview(true)">通过并发布</button>
    </div>
  </template>
</Modal>
<Modal v-if="stopReleaseDialog" title="停止本次发布" @close="!busy&&(stopReleaseDialog=false)">
  <p v-if="exactUrlReleaseBlocked">停止后会保留本次提交的配置{{cap?.activeRevisionId?'，当前线上版本不变':'，此版本不会上线'}}。你可以继续编辑或等平台支持后再发布。</p>
  <p v-else>系统会停止本次发布并恢复发布前的配置。恢复后可通过「编辑接口」创建草稿。</p>
  <p v-if="launchError" class="error" role="alert">{{launchError}}</p>
  <template #footer>
    <div class="actions">
      <button type="button" :disabled="busy" @click="stopReleaseDialog=false">返回</button>
      <button type="button" class="danger" :disabled="busy||!canStopRelease" @click="stopRelease">确认停止</button>
    </div>
  </template>
</Modal>
<Modal v-if="releaseImpact" :title="releaseImpact.mode==='unpublish'?'下架能力':'确认发布到市场'" @close="!busy&&(releaseImpact=undefined)">
  <p class="dialog-context"><strong>{{cap?.name}}</strong><span>{{releaseImpact.mode==='release'?'修订 '+revision?.number+' · '+visibilityLabel:activeVersionLabel}}</span></p>
  <template v-if="releaseImpact.mode==='release'">
    <ul class="release-interfaces"><li v-for="item in interfaces" :key="item.key"><strong>{{item.key}}</strong> <code>{{item.path}}</code></li></ul>
    <p class="muted">平台会发送配置好的连通性检查请求。检查通过、发布成功后，符合可见范围的用户就能在市场找到此能力。</p>
  </template>
  <p v-else class="muted">下架后市场会移除此能力，新的调用会被拒绝。</p>
  <p v-if="releaseImpact.activeGrants" class="small muted">当前有效授权 {{releaseImpact.activeGrants}} 个</p>
  <p v-if="launchError" class="error" role="alert">{{launchError}}</p>
  <template #footer>
    <div class="actions">
      <button type="button" :disabled="busy" @click="releaseImpact=undefined">返回</button>
      <button v-if="releaseImpact.mode==='release'" type="button" class="primary" :disabled="busy||!canPublish" @click="publish">确认发布</button>
      <button v-else type="button" class="danger" :disabled="busy||!canUnpublish" @click="publish">确认下架</button>
    </div>
  </template>
</Modal>
<details v-if="!native&&id&&isAdmin&&cap&&cap.managementMode!=='EDIT_CONFIGURATION'" class="implementation-details"><summary>运行配置与发布记录</summary><section class="panel"><div class="head"><h2>当前运行配置与发布记录</h2><button @click="checkGateway">读取实际配置并对账</button></div><p class="error">{{gatewayError}}</p><template v-if="gatewayState"><p :class="gatewayState.state==='DRIFTED'?'notice warn':'notice'">{{gatewayState.state==='IN_SYNC'?'当前运行配置与发布记录一致':gatewayState.state==='DRIFTED'?'发现外部变更：请核对市场发布记录与网关实际配置':'尚无已登记的部署资源'}} · {{gatewayState.checkedAt}}</p><p v-if="gatewayState.activeRevision?.number!=null" class="small">市场生效版本 #{{gatewayState.activeRevision.number}}</p><div v-for="x in gatewayState.resources" :key="(x.kind || '')+x.name">{{x.kind||'原生资源'}} · {{x.name}}：{{gatewayResourceStates[x.state]||x.state}}<span v-if="x.changedSections?.length"> · 差异范围：{{x.changedSections.join('、')}}</span></div><GatewayDetails :routes="gatewayState.routes" :plugins="gatewayState.plugins"/></template></section></details></template>

<style scoped>
.manage-heading{margin:0 0 24px}
.manage-back{display:inline-block;margin-bottom:8px;font-size:13px}
.manage-title{display:flex;align-items:center;flex-wrap:wrap;gap:8px 12px}
.manage-heading h1{margin:0;font-size:32px;overflow-wrap:anywhere}
.manage-meta{display:flex;gap:0;margin:6px 0 0;color:var(--muted);font-size:13px}
.manage-meta span+span{border-left:1px solid var(--line);margin-left:12px;padding-left:12px}
.launch-layout{display:grid;grid-template-columns:minmax(0,1fr) 264px;align-items:start;gap:20px}
.manage-work,.launch-side{min-width:0}
.launch-side{position:sticky;top:calc(var(--bar-height) + 16px)}
.launch-card{background:var(--surface-inset);border:1px solid var(--line);border-radius:var(--radius);padding:16px}
.launch-heading{display:flex;justify-content:space-between;align-items:baseline;gap:12px;margin-bottom:14px}
.launch-heading h2{font-size:16px;margin:0}
.launch-heading span{font-size:12px;color:var(--muted)}
.launch-steps{position:relative;padding:0;margin:0;list-style:none}
.launch-steps li{display:flex;gap:10px;align-items:center;position:relative;padding:0 0 13px;color:var(--muted);font-size:13px;line-height:22px}
.launch-steps li:not(:last-child)::before{content:'';position:absolute;left:10px;top:22px;bottom:0;border-left:1px solid var(--line)}
.launch-steps li span{display:grid;place-items:center;width:22px;height:22px;border:1px solid var(--line);border-radius:50%;background:var(--surface);font-size:11px;font-weight:650}
.launch-steps li.current{color:var(--primary);font-weight:650}
.launch-steps li.current span{color:#fff;background:var(--primary);border-color:var(--primary)}
.launch-steps li.done{color:var(--ink)}
.launch-steps li.done span{color:var(--primary);background:var(--primary-wash);border-color:var(--line)}
.launch-action{border-top:1px solid var(--line);padding-top:14px}
.launch-action h3{margin:0 0 5px;font-size:14px}
.launch-action p{margin:0 0 12px;color:var(--muted);font-size:13px;overflow-wrap:anywhere}
.launch-action .error{color:#a52722}
.launch-action .launch-warning{color:#815318}
.launch-warning small{display:block;font-size:11px}
.live-version{border-bottom:1px solid var(--line);padding-bottom:10px}
.launch-action>.button,.launch-action>button{width:100%;justify-content:center}
.launch-market-link{font-weight:620;color:var(--primary)}
.stop-release{color:#a52722;margin-top:6px}
.version-history{margin-top:12px;border:1px solid var(--line);background:var(--surface);border-radius:7px}
.version-history>summary{cursor:pointer;padding:10px 14px;color:var(--muted);font-size:13px}
.version-body{padding:0 14px 14px;display:grid;gap:8px}
.version-body .version-select{margin:0}
.version-operation{padding-top:8px;border-top:1px solid var(--line)}
.version-operation p{margin:0 0 4px}
.unpublish-button{margin-top:6px}
.interface-heading{display:flex;align-items:end;justify-content:space-between;gap:12px;margin:0 0 12px;flex-wrap:wrap}
.interface-selection{min-width:0;flex:1 1 200px;max-width:470px}
.interface-selection label{display:block;margin-bottom:4px;font-size:12px;color:var(--muted)}
.interface-selection select{width:100%}
.interface-actions{display:flex;gap:6px}
.remove-interface{color:#a52722}
.interface-tabs{margin-bottom:16px}
.interface-editor{padding:20px}
.interface-key-field{margin-bottom:16px}
.interface-key-field .field{margin-bottom:6px}
.interface-key-field p{margin:4px 0}
.authorization-scope{display:grid;grid-template-columns:1fr 1fr;gap:0 14px}
.operation-field{grid-column:1/-1}
.probe-settings{margin-top:20px;padding:12px 0 0;border-top:1px solid var(--line)}
.probe-settings>summary{cursor:pointer;font-size:14px;font-weight:600}
.probe-settings[open]>p:first-of-type{margin-top:12px}
.interface-editor fieldset:disabled :deep(.selector-search){display:none}
.draft-toolbar{position:sticky;top:var(--bar-height);z-index:3;padding:8px 16px;margin-bottom:12px}
.draft-toolbar-row,.model-connection{display:flex;justify-content:space-between;align-items:center;gap:16px}
.draft-toolbar-row p,.model-connection p{margin:0;color:var(--muted);font-size:13px}
.draft-toolbar .error{margin:8px 0 0}
.model-connection{margin:12px 0 16px;padding:12px 16px;background:var(--surface-inset);border-radius:var(--control-radius)}
.model-connection h3{margin:0 0 3px}
.first-interface h2{margin:0 0 6px;font-size:18px}
.first-interface p{margin-top:0}
.dialog-context{display:flex;flex-wrap:wrap;align-items:center;gap:10px;margin-top:0}
.dialog-context span{color:var(--muted);font-size:13px}
.release-interfaces{list-style:none;padding:0;border-top:1px solid var(--line)}
.release-interfaces li{display:flex;align-items:center;flex-wrap:wrap;gap:10px;padding:7px 0;border-bottom:1px solid var(--line)}
.release-interfaces code{overflow-wrap:anywhere}
.capability-filter{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:16px;margin-bottom:20px}
.capability-filter .check{margin:0}
.implementation-details{margin-top:28px;border-top:1px solid #e5ecef;padding-top:20px}
.implementation-details>summary{cursor:pointer;color:#586f7c;font-size:13px;margin-bottom:18px}
@media(max-width:1120px){
  .launch-layout{grid-template-columns:minmax(0,1fr) 245px;gap:16px}
  .launch-card{padding:15px}
}
@media(max-width:920px){
  .launch-layout{display:flex;flex-direction:column;gap:16px}
  .launch-side,.manage-work{width:100%}
  .launch-side{position:static;order:-1}
}
</style>
