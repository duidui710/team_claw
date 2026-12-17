<script setup lang="ts">
import {grantTimeRestriction,useGrantTime} from '../grant-time';
import {grantInterfaceLabels,invocationScopeLabel,type GrantInterfaceScope} from '../capability-labels';
import {ref,computed,watch,onUnmounted} from 'vue';import {useRoute} from 'vue-router';import {api,command,query,errorMessage,type Page} from '../api';import {useRemote} from '../useRemote';import {user,isAdmin,notify} from '../state';import Modal from '../components/Modal.vue';import Status from '../components/Status.vue';import RemoteState from '../components/RemoteState.vue';import QuotaEditor from '../components/QuotaEditor.vue';
const grantTime=useGrantTime();
const importingKey=ref(false),importedKey=ref('');
const removingMember=ref<{userId:string;label:string}>();
const removalError=ref('');
const route=useRoute(),id=computed(()=>String(route.params.id)),tab=ref('interfaces'),showRotate=ref(false),showKey=ref(false),rawKey=ref(''),handover=ref(60),busy=ref(false),formError=ref(''),memberAccount=ref(''),memberError=ref(''),operation=ref<any>(),keyTimer=ref<ReturnType<typeof setTimeout>>();let poll:ReturnType<typeof setTimeout>|undefined;let alive=true;
const r=useRemote(async signal=>{const [app,grants,members,ops,adminAccess]=await Promise.all([api('/applications/'+id.value,{signal}),api<Page>('/grants/page?'+query({applicationId:id.value,limit:100}),{signal}),api<any[]>('/applications/'+id.value+'/members',{signal}),api<Page>('/operations/page?'+query({applicationId:id.value,limit:10}),{signal}),api<Page>('/applications/'+id.value+'/administrator-access/page?'+query({limit:100}),{signal}).then(data=>({data,error:''})).catch(e=>({data:undefined,error:errorMessage(e)}))]);return{app,grants,members,ops,adminAccess}});watch(id,()=>{clearKey();operation.value=undefined;clearTimeout(poll);r.load()},{immediate:true});const canManage=computed(()=>isAdmin.value||r.data.value?.app.ownerId===user.value?.userId);
const allGrantRows=computed(()=>[...(r.data.value?.grants.items||[]),...(r.data.value?.adminAccess.data?.items||[])]);const currentGrantRows=computed(()=>allGrantRows.value.filter(g=>!['REVOKED','REJECTED'].includes(g.state)).map(g=>({...g,interfaceLabels:grantInterfaceLabels(g)})));const historicalGrantRows=computed(()=>allGrantRows.value.filter(g=>['REVOKED','REJECTED'].includes(g.state)));const loadingAccess=ref(false);
async function loadMoreAccess(kind:'requests'|'administrator'){const data=r.data.value;if(!data)return;const page=kind==='requests'?data.grants:data.adminAccess.data;if(!page?.hasMore)return;const appId=id.value;loadingAccess.value=true;try{const url=kind==='requests'?'/grants/page?'+query({applicationId:appId,limit:100,cursor:page.nextCursor}):'/applications/'+appId+'/administrator-access/page?'+query({limit:100,cursor:page.nextCursor});const next=await api<Page>(url);if(id.value!==appId)return;page.items.push(...next.items);page.nextCursor=next.nextCursor;page.hasMore=next.hasMore}catch(e){notify(errorMessage(e))}finally{loadingAccess.value=false}}
const quotaInterfaces=computed(()=>{
  const options=new Map<string,{id:string;label:string}>();
  for(const grant of r.data.value?.grants.items||[]){
    if(grant.state!=='ACTIVE')continue;
    const scopes=new Map<string,GrantInterfaceScope>((grant.interfaceScopes||[]).map((scope:GrantInterfaceScope)=>[scope.interfaceId,scope]));
    for(const interfaceId of grant.interfaceIds||[]){
      const scope=scopes.get(interfaceId);
      if(!scope&&options.has(interfaceId))continue;
      const capability=grant.capabilityName||'已授权能力';
      const label=scope?`${capability} · ${scope.key} · ${invocationScopeLabel(scope)}`:`${capability} · ${interfaceId}`;
      options.set(interfaceId,{id:interfaceId,label});
    }
  }
  return [...options.values()];
});
function clearKey(){rawKey.value='';showKey.value=false;clearTimeout(keyTimer.value)}async function reveal(){busy.value=true;try{const receipt=await command('/applications/'+id.value+'/credential-receipts');const result=await command('/credential-receipts/'+receipt.receiptId+'/consume');rawKey.value=result.key;showKey.value=true;keyTimer.value=setTimeout(clearKey,60000)}catch(e){notify(errorMessage(e))}finally{busy.value=false}}
async function copy(){try{await navigator.clipboard.writeText(rawKey.value);notify('Key已复制，请仅在受信环境使用。')}catch{notify('未获剪贴板权限，请手动复制。')}}
function openKeyEdit(importing=false){
 importingKey.value=importing;importedKey.value='';formError.value='';showRotate.value=true;
}
function closeKeyEdit(){importedKey.value='';showRotate.value=false}
watch(id,()=>{closeKeyEdit();removingMember.value=undefined;removalError.value='';memberError.value='';memberAccount.value=''});
watch([id,()=>route.query.tab],()=>{tab.value=route.query.tab==='keys'?'keys':'interfaces'},{immediate:true});
async function rotate(){
 if(busy.value||(importingKey.value&&!importedKey.value))return;
 busy.value=true;formError.value='';
 try{
  operation.value=await command('/applications/'+id.value+'/credentials',{
   handoverSeconds:handover.value,customKey:importingKey.value?importedKey.value:undefined,
  },r.data.value!.app.version);
  closeKeyEdit();
  pollOperation(operation.value.operationId);
 }catch(e){formError.value=errorMessage(e)}
 finally{busy.value=false}
}
async function pollOperation(op:string){try{const value=await api('/operations/'+op);if(!alive)return;operation.value=value;if(['SUCCEEDED','FAILED','CANCELLED'].includes(value.state)){await r.load();return}poll=setTimeout(()=>pollOperation(op),2000)}catch(e){if(alive)notify(errorMessage(e))}}
function askRemoveMember(member:{userId:string;username?:string}) {
  if(busy.value)return;
  removalError.value='';
  removingMember.value={userId:member.userId,label:member.username||member.userId};
}
async function changeMember(removeUserId?:string) {
  const username=memberAccount.value.trim();
  const app=r.data.value?.app;
  if(busy.value||!app||(!removeUserId&&!username))return;
  const appId=id.value;
  const error=removeUserId?removalError:memberError;
  busy.value=true;
  error.value='';
  try {
    const endpoint='/applications/'+appId+'/members';
    if(removeUserId)await api(endpoint+'/'+encodeURIComponent(removeUserId),{method:'DELETE',version:app.version});
    else await api(endpoint,{method:'POST',body:{username},version:app.version});
    if(!alive||id.value!==appId)return;
    if(removeUserId)removingMember.value=undefined;
    else memberAccount.value='';
    await r.load();
    notify(removeUserId?'协作者已移除':'协作者已添加');
  }catch(e){if(alive&&id.value===appId)error.value=errorMessage(e)}
  finally{busy.value=false}
}
const operationTime=new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hourCycle:'h23'});
function showOperationTime(value:string){
  const instant=new Date(value);
  return Number.isNaN(instant.getTime())?'时间暂不可用':operationTime.format(instant)+'（北京时间）';
}
function nativeAccessLabel(value:string){return ({ALLOWED:'应用Key授权配置：允许',DENIED:'应用Key授权配置：未授权',UNRESTRICTED:'当前配置：未启用应用Key鉴权',PARTIAL:'当前访问配置：部分入口允许',UNAVAILABLE:'当前接口已变更或下线',UNKNOWN:'当前访问配置暂不可确认'} as Record<string,string>)[value]||'当前访问配置暂不可确认'}
function grantRecordLabel(value:string){return ({REQUESTED:'待审批',APPLYING:'处理中',ACTIVE:'已批准',REVOKING:'撤销中',REVOKED:'已撤销',REJECTED:'已拒绝'} as Record<string,string>)[value]||value}
function conceal(){if(document.hidden)clearKey()}document.addEventListener('visibilitychange',conceal);onUnmounted(()=>{alive=false;clearKey();clearTimeout(poll);document.removeEventListener('visibilitychange',conceal)});
</script>
<template><RemoteState :loading="r.loading.value" :error="r.error.value" @retry="r.load"><template v-if="r.data.value"><div class="head"><div><h1>{{r.data.value.app.name}}</h1><p class="muted">应用身份与Key分离，授权绑定到具体能力接口。</p></div><Status v-if="r.data.value.app.status!=='ACTIVE'" :value="r.data.value.app.status"/></div><div class="tabs"><button v-for="t in [['interfaces','授权接口'],['keys','Key与协作'],['operations','操作记录'],['quota','累计配额']]" :key="t[0]" :class="{active:tab===t[0]}" @click="tab=t[0]">{{t[1]}}</button></div><section v-if="tab==='interfaces'" class="panel table-wrap"><h2>接口授权</h2>
<p v-if="canManage && currentGrantRows.some(g=>g.state==='ACTIVE' || g.nativeAccessConfiguration==='ALLOWED')" class="app-call-next">
  <button type="button" @click="tab='keys'">{{r.data.value.app.hasActiveCredential?'查看应用 Key':'配置应用 Key'}}</button>
  <RouterLink :to="{path:'/observations',query:{applicationId:id}}">查看调用与用量</RouterLink>
</p><p v-if="!currentGrantRows.length&&!r.data.value.adminAccess.error" class="empty">{{r.data.value.grants.hasMore||r.data.value.adminAccess.data?.hasMore?'已加载记录中暂无当前授权，可继续加载。':'暂无当前接口授权。'}}<RouterLink to="/market">去能力市场申请</RouterLink></p><table v-if="currentGrantRows.length"><thead><tr><th>能力</th><th>状态</th><th>授权接口</th><th>有效期</th></tr></thead><tbody><tr v-for="g in currentGrantRows" :key="g.grantId"><td><RouterLink :to="'/capabilities/'+g.capabilityId">{{g.capabilityName||g.capabilityId}}</RouterLink></td><td><template v-if="g.nativeAccessConfiguration"><span>{{(['ALLOWED','PARTIAL'].includes(g.nativeAccessConfiguration)?grantTimeRestriction(g,grantTime):'')||nativeAccessLabel(g.nativeAccessConfiguration)}}</span><small v-if="g.origin==='ADMIN_CONFIGURED'" class="muted">管理员配置</small><small v-else class="muted">申请记录：{{grantRecordLabel(g.state)}}</small></template><span v-else-if="grantTimeRestriction(g,grantTime)">{{grantTimeRestriction(g,grantTime)}}</span><Status v-else :value="g.state"/></td><td class="grant-scope">
  <template v-if="g.nativeAccessConfiguration">默认接口</template>
  <template v-else>
    <ul v-if="g.interfaceLabels.labels.length" class="grant-interface-list">
      <li v-for="scope in g.interfaceLabels.labels" :key="scope.key"><strong>{{scope.key}}</strong><code>{{scope.endpoint}}</code></li>
    </ul>
    <span v-if="g.interfaceLabels.unknownCount" class="muted">{{g.interfaceLabels.unknownCount}} 个授权接口在当前发布版本中找不到</span>
    <span v-else-if="!g.interfaceLabels.labels.length" class="muted">暂无接口信息</span>
  </template>
</td><td>{{g.validFrom||'不限开始'}}<small>{{g.expiresAt||'未设置截止'}}</small></td></tr></tbody></table><details v-if="historicalGrantRows.length"><summary>历史申请（已加载 {{historicalGrantRows.length}} 条）</summary><table><thead><tr><th>能力</th><th>申请结果</th></tr></thead><tbody><tr v-for="g in historicalGrantRows" :key="g.grantId"><td><RouterLink :to="'/capabilities/'+g.capabilityId">{{g.capabilityName||g.capabilityId}}</RouterLink></td><td><span>{{grantRecordLabel(g.state)}}</span><small v-if="g.state==='REJECTED'" class="grant-rejection">{{g.rejectionReason||'未记录拒绝原因'}}</small></td></tr></tbody></table></details><p v-if="r.data.value.adminAccess.error" class="notice warn">部分管理员配置的访问权限暂时无法读取，请稍后刷新。</p><div class="actions"><button v-if="r.data.value.grants.hasMore" :disabled="loadingAccess" @click="loadMoreAccess('requests')">加载更多申请记录</button><button v-if="r.data.value.adminAccess.data?.hasMore" :disabled="loadingAccess" @click="loadMoreAccess('administrator')">加载更多管理员配置</button></div><p class="small muted">接口路径和试用条件可从能力详情查看。正式调用使用此应用已生效的 Key。</p></section><section v-if="tab==='keys'" class="panel"><h2>应用Key</h2><p class="muted">{{r.data.value.app.hasActiveCredential?'当前已有验证生效的Key':'尚无验证生效的Key'}}</p><div class="actions"><button :disabled="busy||!r.data.value.app.hasActiveCredential" @click="reveal">查看当前Key</button><button v-if="canManage" class="primary" :disabled="busy" @click="openKeyEdit()">{{r.data.value.app.hasActiveCredential?'更换Key':'生成Key'}}</button>
<button v-if="canManage" type="button" :disabled="busy" @click="openKeyEdit(true)">导入已有 Key</button></div><p class="small muted">需要透传给上游时，导入上游签发的 Key。</p><h2 style="margin-top:28px">应用协作者</h2><div v-for="m in r.data.value.members" :key="m.userId" class="list-line statusline"><span>{{m.username||m.userId}}</span><button v-if="canManage" :disabled="busy" @click="askRemoveMember(m)">移除</button></div><p v-if="!r.data.value.members.length" class="small muted">还没有协作者。</p>
<form v-if="canManage" class="member-form" @submit.prevent="changeMember()">
  <label class="field">协作者账号<input v-model="memberAccount" required maxlength="64" placeholder="输入对方的登录账号" autocomplete="off" :disabled="busy"></label>
  <button :disabled="busy||!memberAccount.trim()">添加协作者</button>
</form>
<p v-if="memberError" class="error" role="alert">{{memberError}}</p>
<p class="small muted">协作者可以查看应用的授权、调用记录和用量，也可以查看已生效的应用 Key；不能更换 Key 或管理协作者。</p></section><QuotaEditor v-if="tab==='quota'" :application-id="id" :interfaces="quotaInterfaces"/><section v-if="tab==='operations'||operation" class="panel"><h2>Key操作状态</h2><div v-if="operation" class="notice"><template v-if="operation.executionPhase==='HANDOVER'&&operation.retireAt">
  <strong>新旧 Key 交接中</strong>
  <p>两个 Key 均可调用。旧 Key 预计于 {{showOperationTime(operation.retireAt)}} 停用。</p>
</template>
<template v-else>
  <Status :value="operation.state"/>
  <span v-if="operation.executionPhase==='RETIRE'&&!['SUCCEEDED','FAILED','CANCELLED'].includes(operation.state)"> 正在停用旧 Key</span>
  <span v-else-if="!['SUCCEEDED','FAILED','CANCELLED'].includes(operation.state)"> 正在配置应用 Key</span>
</template><p v-if="operation.errorCode">{{operation.errorCode}}</p></div><div v-for="o in r.data.value.ops.items" :key="o.operationId" class="list-line statusline"><span>{{o.kind}} · <Status :value="o.state"/></span><button @click="pollOperation(o.operationId)">跟踪状态</button></div><p class="small muted">变更受理后需要短暂时间生效，请以最终执行状态为准。</p></section><RouterLink :to="{path:'/observations',query:{applicationId:id}}">查看此应用调用与用量</RouterLink></template></RemoteState>
<Modal v-if="removingMember" title="移除协作者" :dismissible="!busy" @close="removingMember=undefined">
  <p>要移除协作者「{{removingMember.label}}」吗？移除后，对方将无法再通过协作者身份访问这个应用。</p>
  <p class="notice warn">已复制的 Key 不会自动失效。如需停用旧 Key，请另行更换应用 Key，并等待交接结束。</p>
  <p v-if="removalError" class="error" role="alert">{{removalError}}</p>
  <template #footer><div class="actions">
    <button type="button" :disabled="busy" @click="removingMember=undefined">取消</button>
    <button type="button" class="primary" :disabled="busy" @click="changeMember(removingMember.userId)">{{busy?'正在移除…':'确认移除'}}</button>
  </div></template>
</Modal>
<Modal v-if="showRotate" :title="importingKey?'导入已有 Key':'配置应用Key交接'" @close="closeKeyEdit">
<label v-if="importingKey" class="field">上游签发的 Key
 <input v-model="importedKey" type="password" autocomplete="off" maxlength="256" aria-label="上游签发的 Key" aria-describedby="imported-key-help" :disabled="busy">
 <small id="imported-key-help">只输入 Key 本身。透传接口鉴权后会原样转发请求中的 Bearer 凭据。</small>
</label><template v-if="r.data.value?.app.hasActiveCredential"><label class="field">交接时间（秒）<input v-model.number="handover" type="number" min="1" max="604800"></label><p class="small muted">交接期间新旧 Key 都可使用，到期停用旧 Key。</p></template><p class="error">{{formError}}</p><button class="primary" :disabled="busy||(importingKey&&!importedKey)" @click="rotate">确认提交</button></Modal><Modal v-if="showKey" title="当前应用 Key" @close="clearKey"><div class="notice warn">Key仅暂存于当前页面内存，60秒后或离开页面时清除。请勿分享给无关人员。</div><pre>{{rawKey}}</pre><button @click="copy">复制Key</button></Modal></template>

<style scoped>
.grant-interface-list{list-style:none;padding:0;margin:0;display:grid;gap:8px}
.grant-scope{overflow-wrap:anywhere}
.grant-interface-list code{display:block;white-space:normal;color:var(--muted)}
.grant-rejection{display:block;margin-top:4px;white-space:pre-wrap;overflow-wrap:anywhere;color:var(--muted)}
.app-call-next{display:flex;gap:12px;flex-wrap:wrap;align-items:center}
.member-form{display:flex;align-items:flex-end;flex-wrap:wrap;gap:10px;margin-top:14px}
.member-form .field{width:min(320px,100%);margin:0}
</style>
