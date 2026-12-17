<script setup lang="ts">
import {computed,onUnmounted,ref,watch} from 'vue';
import {api,command,errorMessage,query,type Page} from '../api';
import {followOperation,type Operation} from '../operation-tracking';
import {grantTimeRestriction,useGrantTime} from '../grant-time';
import Modal from './Modal.vue';

const props=defineProps<{capabilityId:string;directEnabled?:boolean}>();
const page=ref<Page>(),directPage=ref<Page>(),loading=ref(false),directLoading=ref(false),unrestricted=ref(false),busy=ref(false),error=ref(''),directError=ref(''),selected=ref<any>(),operation=ref<Operation>();
let generation=0,tracking:AbortController|undefined;
const labels:Record<string,string>={REQUESTED:'申请待审核',APPLYING:'正在开通',ACTIVE:'申请已批准',REVOKING:'正在撤销',REVOKED:'申请已撤销',REJECTED:'申请已拒绝'};
const access:Record<string,string>={ALLOWED:'当前允许',DENIED:'当前未授权',PARTIAL:'部分入口允许',UNRESTRICTED:'接口未限制访问',UNAVAILABLE:'接口暂不可用',UNKNOWN:'当前配置无法确认'};
const now=useGrantTime();
function currentAccess(grant:any){
 if(['ALLOWED','PARTIAL'].includes(grant.nativeAccessConfiguration)){
  const time=grantTimeRestriction(grant,now.value);
  if(time)return time;
 }
 return access[grant.nativeAccessConfiguration]||'暂不可确认';
}
function displayTime(value:string){return new Date(value).toLocaleString('zh-CN',{hour12:false});}
const currentGrants=computed(()=>page.value?.items.filter(g=>!['REVOKED','REJECTED'].includes(g.state))||[]);
const historicalGrants=computed(()=>page.value?.items.filter(g=>['REVOKED','REJECTED'].includes(g.state))||[]);

async function load(more=false){
 const scope=props.capabilityId,sequence=generation;loading.value=true;error.value='';
 try{
  const next=await api<Page>('/grants/page?'+query({capabilityId:scope,limit:50,cursor:more?page.value?.nextCursor:undefined}));
  if(sequence!==generation||scope!==props.capabilityId)return;
  page.value=more&&page.value?{...next,items:[...page.value.items,...next.items]}:next;
 }catch(e){if(sequence===generation)error.value=errorMessage(e)}finally{if(sequence===generation)loading.value=false}
}
async function loadDirect(more=false){
 if(!props.directEnabled){directPage.value=undefined;unrestricted.value=false;directError.value='';return}
 const scope=props.capabilityId,sequence=generation;directLoading.value=true;directError.value='';
 try{
  const next=await api<{page:Page;hasUnrestrictedTarget:boolean}>('/market/capabilities/'+scope+'/administrator-access/page?'+query({limit:50,cursor:more?directPage.value?.nextCursor:undefined}));
  if(sequence!==generation||scope!==props.capabilityId)return;
  directPage.value=more&&directPage.value?{...next.page,items:[...directPage.value.items,...next.page.items]}:next.page;unrestricted.value=next.hasUnrestrictedTarget;
 }catch(e){if(sequence===generation)directError.value=errorMessage(e)}finally{if(sequence===generation)directLoading.value=false}
}
function refresh(){void load();void loadDirect()}
defineExpose({refresh});
async function revoke(){
 const row=selected.value,scope=props.capabilityId;if(!row||busy.value)return;
 busy.value=true;error.value='';operation.value=undefined;
 try{
  const cap=await api('/capabilities/'+scope);
  const started=await command('/grants/'+row.grantId+'/revoke',{},cap.version);
  selected.value=undefined;operation.value=started;
  tracking?.abort();const controller=new AbortController();tracking=controller;
  const result=await followOperation(signal=>api('/capability-operations/'+started.operationId,{signal}),value=>{operation.value=value},controller.signal);
  if(scope!==props.capabilityId||controller.signal.aborted)return;
  await Promise.all([load(),loadDirect()]);
  if(result.state!=='SUCCEEDED')error.value='撤销未完成，请核对操作状态'+(result.errorCode?'：'+result.errorCode:'');
 }catch(e){error.value='无法确认撤销结果，请先刷新后查看。'+errorMessage(e)}finally{busy.value=false}
}
watch(()=>[props.capabilityId,props.directEnabled],()=>{generation++;tracking?.abort();page.value=undefined;directPage.value=undefined;unrestricted.value=false;selected.value=undefined;operation.value=undefined;refresh()},{immediate:true});
onUnmounted(()=>{generation++;tracking?.abort()});
</script>

<template>
 <section class="panel table-wrap">
  <div class="statusline"><h2>应用授权</h2><button :disabled="loading||directLoading" @click="refresh">刷新</button></div>
  <p class="small muted">查看应用申请及管理员配置的访问权限；直接配置的权限可在上方接口编辑中维护。历史申请会保留，当前访问配置反映应用现在的权限。</p>
  <p v-if="unrestricted" class="notice">此能力至少有一个入口未限制应用访问。</p>
  <p v-if="(loading&&!page)||(directLoading&&!directPage)" class="muted">正在读取授权…</p>
  <p v-else-if="!currentGrants.length&&!directPage?.items.length&&!error&&!directError&&!unrestricted" class="empty">{{page?.hasMore||directPage?.hasMore?'已加载记录中暂无当前授权，可继续加载。':'暂无当前应用授权。'}}</p>
  <table v-if="currentGrants.length||directPage?.items.length"><thead><tr><th>应用</th><th>授权情况</th><th>当前访问配置</th><th>操作</th></tr></thead><tbody>
   <tr v-for="g in currentGrants" :key="g.grantId"><td>{{g.applicationName}}</td><td>{{labels[g.state]||g.state}}<small v-if="g.validFrom" class="muted">开始 {{displayTime(g.validFrom)}}</small><small v-if="g.expiresAt" class="muted">到期 {{displayTime(g.expiresAt)}}</small></td><td>{{currentAccess(g)}}</td><td><button v-if="g.state==='ACTIVE'" :disabled="busy" @click="selected=g">撤销授权</button></td></tr>
   <tr v-for="g in directPage?.items" :key="'direct-'+g.applicationId"><td>{{g.applicationName}}</td><td>管理员配置</td><td>{{access[g.nativeAccessConfiguration]||'暂不可确认'}}</td><td>在上方编辑接口配置</td></tr>
  </tbody></table>
  <details v-if="historicalGrants.length"><summary>历史申请（已加载 {{historicalGrants.length}} 条）</summary><table><thead><tr><th>应用</th><th>申请结果</th></tr></thead><tbody><tr v-for="g in historicalGrants" :key="g.grantId"><td>{{g.applicationName}}</td><td>{{labels[g.state]||g.state}}</td></tr></tbody></table></details>
  <div class="actions"><button v-if="page?.hasMore" :disabled="loading" @click="load(true)">加载更多申请记录</button><button v-if="directPage?.hasMore" :disabled="directLoading" @click="loadDirect(true)">加载更多管理员配置</button></div>
  <p v-if="operation" class="notice" role="status">{{operation.state==='SUCCEEDED'?'撤销已完成':operation.state==='FAILED'||operation.state==='BLOCKED'?'撤销未完成':'正在处理撤销'}}<span v-if="operation.errorCode">：{{operation.errorCode}}</span></p>
  <p v-if="error" class="error" role="alert">{{error}}</p>
  <p v-if="directError" class="error" role="alert">管理员配置暂时无法读取：{{directError}}</p>
 </section>
 <Modal v-if="selected" title="撤销应用授权" @close="selected=undefined"><p>确认撤销“{{selected.applicationName}}”对该接口的申请授权？</p><p class="small muted">撤销生效后，该应用将不能通过此授权调用接口。</p><div class="actions"><button :disabled="busy" @click="selected=undefined">取消</button><button class="danger" :disabled="busy" @click="revoke">确认撤销</button></div></Modal>
</template>
