<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { api, ApiError } from '../api';

type Identity={name:string;uid:string;resourceVersion:string;gateway:string;namespace:string;kind:'Ingress'};
type Upstream={upstreamId:string;name:string;version:number;authMode:string;state:string};
type Candidate={identity:Identity;path:string;upstreamPath:string;upstream:Upstream;confirmationVersion:string};
const props=defineProps<{identity:Identity;registrations:Upstream[]}>();
const endpoint='/platform/gateway/directory/routes/ingress-draft';
const matches=computed(()=>props.registrations.filter(item=>item.state==='MATCHED'&&item.authMode==='PASS_THROUGH'));
const upstreamId=ref(''),checking=ref(false),saving=ref(false),error=ref('');
const draft=ref<Candidate>(),result=ref<{capabilityId:string;revisionId:string}>();
const draftName=ref(''), expectedStatus=ref<number|null>(null), readOnlyCheck=ref(false);
let request:AbortController|undefined;
let attempt:{body:string;key:string}|undefined;
function resetCheck(){
  request?.abort();request=undefined;checking.value=false;draft.value=undefined;error.value='';
  readOnlyCheck.value=false;expectedStatus.value=null;
}
watch(upstreamId,resetCheck,{flush:'sync'});
onBeforeUnmount(()=>request?.abort());
function selection(){const {name,uid,resourceVersion}=props.identity;return {name,uid,resourceVersion,upstreamId:upstreamId.value};}
function explain(e:unknown){
  if(!(e instanceof ApiError))return '未能完成操作，请稍后重试。';
  if(e.code==='GATEWAY_INVENTORY_UNAVAILABLE')return '暂时无法完整读取网关配置。请检查网关连接和市场账号的读取权限后重试。';
  if(e.code==='NETWORK_UNAVAILABLE')return '未收到结果。请保留当前填写内容，点击「创建草稿」重试；同一请求不会创建第二份。';
  return e.message;
}
async function preview(){
  if(!upstreamId.value||checking.value||saving.value)return;
  resetCheck();const controller=new AbortController();request=controller;checking.value=true;
  try{
    const candidate=await api<Candidate>(endpoint+'?'+new URLSearchParams(selection()),{signal:controller.signal});
    if(controller.signal.aborted)return;
    const id=props.identity;
    if(candidate.identity.name!==id.name||candidate.identity.uid!==id.uid||candidate.identity.resourceVersion!==id.resourceVersion||
       candidate.identity.gateway!==id.gateway||candidate.identity.namespace!==id.namespace||candidate.identity.kind!==id.kind||
       candidate.upstream.upstreamId!==upstreamId.value){error.value='核对结果不属于当前路由或上游，请重新核对。';return;}
    draftName.value=id.name.slice(0,100);draft.value=candidate;
  }catch(e){if(!controller.signal.aborted)error.value=explain(e);}
  finally{if(request===controller){request=undefined;checking.value=false;}}
}
async function save(){
  if(!draft.value||saving.value||!readOnlyCheck.value||!draftName.value.trim()||expectedStatus.value==null)return;
  const body={selection:selection(),confirmationVersion:draft.value.confirmationVersion,draftName:draftName.value.trim(),expectedStatus:expectedStatus.value,readOnlyCheck:true};
  const signature=JSON.stringify(body);
  if(attempt?.body!==signature)attempt={body:signature,key:crypto.randomUUID()};
  saving.value=true;error.value='';
  try{result.value=await api(endpoint,{method:'POST',body,idem:attempt.key});}
  catch(e){
    error.value=explain(e);
    if(e instanceof ApiError&&e.status===409&&e.code!=='IDEMPOTENCY_CONFLICT')draft.value=undefined;
  }finally{saving.value=false;}
}
</script>

<template>
  <details class="native-draft">
    <summary>从这条路由创建私有草稿</summary>
    <p>只把能保留的路由设置带入市场。不会改动 Higress，不会继承网关授权，也不会发布或占用调用路径。</p>
    <div v-if="result" class="notice" role="status">
      已创建私有草稿。原路由仍由 Higress 管理。
      <RouterLink :to="{path:'/manage/'+result.capabilityId,query:{revision:result.revisionId}}">打开草稿继续编辑</RouterLink>
    </div>
    <template v-else>
      <p v-if="!matches.length">没有可用的透传上游。请先在「上游服务资源」核对来源登记；这里不会按名称猜测或复制密钥。</p>
      <form v-else class="toolbar" @submit.prevent="preview">
        <label>市场上游
          <select v-model="upstreamId" :disabled="saving" required>
            <option value="">请选择已核对的上游</option>
            <option v-for="option in matches" :key="option.upstreamId" :value="option.upstreamId">{{option.name}}（版本 {{option.version}}）</option>
          </select>
        </label>
        <button type="submit" :disabled="!upstreamId||checking||saving">{{checking?'正在核对…':'检查能否导入'}}</button>
      </form>
      <form v-if="draft" class="panel" @submit.prevent="save">
        <h3>确认草稿内容</h3>
        <p>原路由精确匹配 <code>{{draft.path}}</code>，转发至「{{draft.upstream.name}}」的 <code>{{draft.upstreamPath}}</code>。</p>
        <p>以后提交发布时，市场会单独检查路径是否可用，并要求配置市场的调用授权。本次不会运行上线检查。</p>
        <fieldset :disabled="saving">
          <label>草稿名称 <input v-model="draftName" maxlength="100" required /></label>
          <label>上线检查预期状态码 <input v-model.number="expectedStatus" type="number" min="200" max="299" step="1" required placeholder="例如 200" /></label>
          <label class="inline"><input v-model="readOnlyCheck" type="checkbox" required /> 我确认对上述接口发送 GET 请求不会修改数据，也不会触发业务操作。</label>
        </fieldset>
        <button type="submit" :disabled="saving||!readOnlyCheck||!draftName.trim()||expectedStatus==null">{{saving?'正在创建…':'创建草稿'}}</button>
      </form>
      <p v-if="error" class="error" role="alert">{{error}}</p>
    </template>
  </details>
</template>

<style scoped>
.native-draft { margin-block: 12px; }
fieldset { border: 0; padding: 0; display: grid; gap: 10px; margin: 0 0 12px; }
.inline { display: flex; align-items: baseline; gap: 8px; }
.inline input { flex: none; width: auto; }
</style>
