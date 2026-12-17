<script setup lang="ts">
import {computed,onScopeDispose,ref,watch} from 'vue';
import {api,ApiError,errorMessage} from '../api';
import {isAdmin} from '../state';
import {useRemote} from '../useRemote';
import RemoteState from './RemoteState.vue';

type Quota = {
  account?: { remainingTokens: number; version: number; projectedVersion: number | null } | null;
  gatewayRemainingTokens?: number | null;
  gatewayState: string;
  pendingUsageCalls: number;
  ledger: { id: string; kind: string; reason?: string; deltaTokens: number; createdAt?: string }[];
};
const props=defineProps<{applicationId:string; interfaces:{id:string;label:string}[]}>();
const iface=ref(''),tokens=ref(''),reason=ref(''),saving=ref(false),feedback=ref(''),error=ref('');
let alive=true;
onScopeDispose(()=>{alive=false});
watch(()=>props.interfaces,options=>{
  if(!options.some(item=>item.id===iface.value))iface.value=options[0]?.id||'';
},{immediate:true});
const url=computed(()=>iface.value?`/applications/${encodeURIComponent(props.applicationId)}/interfaces/${encodeURIComponent(iface.value)}`:'');
const quota=useRemote(signal=>url.value?api<Quota>(url.value+'/token-quota',
  {signal:AbortSignal.any([signal,AbortSignal.timeout(10000)])}):Promise.resolve(undefined),
  {formatError:e=>e instanceof ApiError&&e.message==='累计Token配额仅适用于MODEL接口'
    ?'该接口不使用模型用量配额，请选择模型接口。':errorMessage(e)});
const data=quota.data;
const adjustment=ref<{id:string;url:string;tokens:number;reason:string}>();
watch(url,()=>{tokens.value='';reason.value='';feedback.value='';error.value='';adjustment.value=undefined;void quota.load()},{immediate:true});
const gatewayStates:Record<string,string>={UNALLOCATED:'尚未同步额度',AVAILABLE:'额度可用',EXHAUSTED:'额度已用完',UNAVAILABLE:'暂时查不到',};
const number=new Intl.NumberFormat('zh-CN');
const clock=new Intl.DateTimeFormat('zh-CN',{dateStyle:'medium',timeStyle:'short'});
const balance=(value?:number|null,fallback='尚未分配')=>value==null?fallback:`${number.format(value)} Token`;
function time(value?:string){const parsed=value&&new Date(value);return parsed&&!Number.isNaN(parsed.valueOf())?clock.format(parsed):'—'}
async function adjust(){
  if(!isAdmin.value||!url.value||saving.value)return;
  const target=url.value,value=Number(tokens.value),note=reason.value.trim();
  if(!adjustment.value&&(!Number.isSafeInteger(value)||value===0||Math.abs(value)>1_000_000_000_000||!note||note.length>200)){
    error.value='请输入非零整数，单次最多增减 1 万亿 Token，并填写 200 字以内的原因。';return;
  }
  // If a response is lost, only retry that exact adjustment with the same operation key.
  const requested=adjustment.value??{id:crypto.randomUUID(),url:target,tokens:value,reason:note};
  const current=()=>alive&&target===url.value&&adjustment.value===requested;
  saving.value=true;error.value='';feedback.value='';adjustment.value=requested;
  try{
    await api(requested.url+'/token-quota-adjustments',{method:'POST',idem:requested.id,
      body:{tokens:requested.tokens,reason:requested.reason}});
    if(!current())return;
    tokens.value='';reason.value='';adjustment.value=undefined;
    feedback.value='配额调整已记账。实际可用额度以调用端余额为准。';
    await quota.load();
  }catch(e){
    if(!current())return;
    if(e instanceof ApiError&&e.status>=400&&e.status<500&&e.status!==408){
      adjustment.value=undefined;error.value=errorMessage(e);
    }else{
      error.value='暂时无法确认调整结果。可以按原内容重试，系统不会重复记账。';
    }
  }finally{saving.value=false}
}
</script>

<template>
  <section class="panel quota-editor">
    <h2>累计 Token 配额</h2>
    <p class="small muted">仅适用于模型接口。账面额度记录用量和调整；调用端额度可能稍晚更新。</p>
    <p v-if="!interfaces.length" class="muted">当前没有可查询配额的授权接口。请先在能力市场申请模型接口。</p>
    <template v-else>
      <div class="toolbar quota-query">
        <label class="field">选择接口<select v-model="iface" :disabled="saving||!!adjustment">
          <option v-for="item in interfaces" :key="item.id" :value="item.id">{{item.label}}</option>
        </select></label>
        <button type="button" :disabled="quota.loading.value||saving" @click="quota.load">刷新余额</button>
      </div>
      <RemoteState :loading="quota.loading.value" :error="quota.error.value" @retry="quota.load">
        <template v-if="data">
          <div class="kv"><span>账面余额</span><strong>{{balance(data.account?.remainingTokens)}}</strong>
            <span>调用端余额</span><strong>{{balance(data.gatewayRemainingTokens,'—')}} · {{gatewayStates[data.gatewayState]||'状态待确认'}}</strong>
            <span>待入账调用</span><span>{{number.format(data.pendingUsageCalls)}} 次</span>
          </div>
          <p v-if="data.gatewayState==='UNAVAILABLE'" class="notice warn">当前无法确认调用端额度，请稍后刷新。调用成功不代表余额充足。</p>
          <p v-else-if="data.account&&data.account.version!==data.account.projectedVersion" class="notice">账面额度有新变动，调用端余额尚未同步。</p>
          <details>
            <summary>配额明细（最近 {{data.ledger.length}} 条）</summary>
            <p v-if="!data.ledger.length" class="muted">暂无用量扣减或人工调整记录。</p>
            <div v-else class="table-wrap"><table><thead><tr><th>时间</th><th>变动</th><th>来源</th><th>原因</th></tr></thead><tbody>
              <tr v-for="item in data.ledger" :key="item.id"><td>{{time(item.createdAt)}}</td><td>{{item.deltaTokens>0?'+':''}}{{balance(item.deltaTokens)}}</td><td>{{item.kind==='USAGE'?'用量扣减':item.kind==='ADJUST'?'人工调整':'其他变动'}}</td><td>{{item.reason||'—'}}</td></tr>
            </tbody></table></div>
          </details>
        </template>
      </RemoteState>
      <form v-if="isAdmin&&(data||adjustment)" class="quota-adjust" @submit.prevent="adjust">
        <h3>调整账面额度</h3>
        <div class="grid two"><label class="field">增减数量（Token）
          <input v-model="tokens" type="number" step="1" min="-1000000000000" max="1000000000000" placeholder="例如 1000 或 -1000" required :disabled="saving||!!adjustment">
        </label><label class="field">调整原因<input v-model="reason" required maxlength="200" :disabled="saving||!!adjustment"></label></div>
        <button class="primary" :disabled="saving||quota.loading.value">{{saving?'正在确认…':adjustment?'重试同一次调整':'确认调整额度'}}</button>
      </form>
      <p v-if="feedback" class="notice" role="status">{{feedback}}</p>
      <p v-if="error" class="error" role="alert">{{error}}</p>
    </template>
  </section>
</template>

<style scoped>
.quota-query{align-items:end;margin:18px 0}.quota-query .field{flex:1;min-width:0;margin:0}.quota-query select{width:100%}
.quota-adjust{margin-top:24px;padding-top:12px;border-top:1px solid var(--line,#e4e9ef)}
details{margin:16px 0}summary{cursor:pointer}.table-wrap{margin-top:10px}td:last-child{overflow-wrap:anywhere}
</style>
