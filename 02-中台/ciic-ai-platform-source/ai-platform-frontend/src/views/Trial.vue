<script setup lang="ts">
import {computed,ref,watch,onUnmounted} from 'vue';import {useRoute,useRouter} from 'vue-router';import {api,command,invokeTrial,errorMessage} from '../api';import {useRemote} from '../useRemote';import RemoteState from '../components/RemoteState.vue';
import {mcpSseCursor} from '../mcpSseCursor';
import {mcpTrialResult,mcpTrialTools} from '../mcpTrialTools';
import McpTrialToolForm from '../components/McpTrialToolForm.vue';
import WebSocketTrial from '../components/WebSocketTrial.vue';
import ModelTrial from '../components/ModelTrial.vue';
import ContractTrial from '../components/ContractTrial.vue';
import CallGuideDetails from '../components/CallGuideDetails.vue';
import type { PublishedCallGuide } from '../published-call-guide';
import { interfaceChoiceLabel } from '../capability-labels';
import { formProtocols } from '../interface-specifications';
import PerformanceFacts from '../components/PerformanceFacts.vue';
import type { CallTiming } from '../callPerformance';
const webSocketMode=ref(false);
const lastEventId=ref('');
const discovery=ref<ReturnType<typeof mcpTrialTools>>();
const advanced=ref(true);
const canSend=computed(()=>!!r.data.value?.policy.enabled&&!!r.data.value.policy.invocationAvailable&&(!r.data.value.policy.sideEffect||ack.value));
const timing=ref<CallTiming>({});
const responseComplete=ref(false);
const route=useRoute(),router=useRouter();
const cap=computed(()=>String(route.params.cap)),iface=computed(()=>String(route.params.iface));
const input=ref('{}'),output=ref(''),status=ref('尚未发送'),error=ref(''),running=ref(false),ack=ref(false),callId=ref(''),previous=ref(''),mcpInitialized=ref(false),protocol=ref('2024-11-05');
let controller:AbortController|undefined;
let selectionGeneration=0;
type TrialInterface = Parameters<typeof interfaceChoiceLabel>[0] & {
 interfaceId:string; protocol:string; protocolLabel:string; revisionId?:string;
 canTrial?:boolean; trialPreparing?:boolean; callGuide?:PublishedCallGuide;
};
const catalog=useRemote(async signal=>{
 const capabilityId=cap.value;
 const path='/market/capabilities/'+encodeURIComponent(capabilityId);
 const [capability,interfaces]=await Promise.all([api<{name:string}>(path,{signal}),api<TrialInterface[]>(path+'/interfaces',{signal})]);
 return {capabilityId,capability,interfaces};
});
const displayCatalog=computed(()=>catalog.data.value?.capabilityId===cap.value?catalog.data.value:undefined);
const trialChoices=computed(()=>displayCatalog.value?.interfaces??[]);
const selectedInterface=computed(()=>trialChoices.value.find(item=>item.interfaceId===iface.value));
const r=useRemote(async signal=>{
 const directory=displayCatalog.value;
 const selected=selectedInterface.value;
 if(!directory||!selected)throw Error('此接口已不在当前发布版本中，请选择其他接口。');
 const policy=await api(`/capabilities/${encodeURIComponent(directory.capabilityId)}/interfaces/${encodeURIComponent(selected.interfaceId)}/trial-policy`,{signal});
 if(selected.revisionId&&selected.revisionId!==policy.revisionId)throw Error('接口发布版本已变化，请重新加载。');
 return {cap:directory.capability,iface:selected,policy};
});
const callGuide=computed(()=>r.data.value?.iface.callGuide);
function switchInterface(event:Event){
 const target=(event.target as HTMLSelectElement).value;
 if(trialChoices.value.some(item=>item.interfaceId===target)&&target!==iface.value)
  void router.push(`/trial/${encodeURIComponent(cap.value)}/${encodeURIComponent(target)}`);
}
async function loadTrial(refreshCatalog=false){
 const generation=++selectionGeneration;
 controller?.abort();controller=undefined;
 running.value=false;discovery.value=undefined;advanced.value=true;ack.value=false;
 error.value='';status.value='尚未发送';webSocketMode.value=false;input.value='{}';output.value='';callId.value='';
 timing.value={};responseComplete.value=false;previous.value='';lastEventId.value='';
 mcpInitialized.value=false;protocol.value='2024-11-05';
 if(refreshCatalog||!displayCatalog.value)await catalog.load();
 if(generation!==selectionGeneration||!displayCatalog.value)return;
 await r.load();
 if(generation!==selectionGeneration)return;
 if(r.data.value?.iface.protocol==='MCP_STREAMABLE_HTTP'){
  const params=callGuide.value?.request.params as {protocolVersion?:string}|undefined;
  if(params?.protocolVersion)protocol.value=params.protocolVersion;
  preset('initialize');
 }else input.value=JSON.stringify(callGuide.value?.request||{},null,2);
}
watch([cap,iface],()=>{void loadTrial()},{immediate:true});
function preset(method:string){input.value=JSON.stringify({jsonrpc:'2.0',...(method.startsWith('notifications/')?{}:{id:1}),method,params:method==='initialize'?{protocolVersion:protocol.value,capabilities:{},clientInfo:{name:'platform-trial',version:'1.0'}}:{}},null,2)}
function mcpAction(method:string){preset(method);void send()}
function prepareTool(name:string,args:Record<string,unknown>={}){
 input.value=JSON.stringify({jsonrpc:'2.0',id:crypto.randomUUID(),method:'tools/call',params:{name,arguments:args}},null,2);
}
function openToolRequest(name:string){prepareTool(name);advanced.value=true}
function invokeTool(name:string,args:Record<string,unknown>){
 if(running.value||!canSend.value)return;
 prepareTool(name,args);void send();
}
async function send(subscribe=false,resume=false){
 if(running.value||!canSend.value)return;
 error.value='';
 let method: string|undefined;
 let requestId: unknown;
 const body=subscribe?'':input.value;
 if(subscribe){
  if(!previous.value){error.value='请先初始化会话。';return}
 }else{
  try{const request=JSON.parse(body);method=request?.method;requestId=request?.id}catch{error.value='请求正文不是有效 JSON。';return}
 }
 if(new TextEncoder().encode(body).byteLength>r.data.value!.policy.maxRequestBytes){
  error.value='请求超过试用策略的正文大小限制。';
  return;
 }
 const isMcp=r.data.value?.iface?.protocol==='MCP_STREAMABLE_HTTP';
 const initialize=isMcp&&method==='initialize';
 const listTools=isMcp&&method==='tools/list';
 if(initialize){previous.value='';mcpInitialized.value=false;lastEventId.value=''}
 if(initialize||listTools)discovery.value=undefined;
 const subscription=subscribe?(resume?{lastEventId:lastEventId.value}:{}):undefined;
 if(subscribe&&!resume)lastEventId.value='';
 running.value=true;
 output.value='';
 callId.value='';
 timing.value={};
 const currentTiming=timing.value;
 responseComplete.value=false;
 status.value='正在调用';
 const active=controller=new AbortController();
 let truncated=false;
 let started: number|undefined;
 try{
  const permit=await command('/trial-permissions',{capabilityId:cap.value,interfaceId:iface.value});
  if(active.signal.aborted){
   await command('/trial-permissions/'+encodeURIComponent(permit.permissionId),undefined,undefined,'DELETE');
   throw new DOMException('Cancelled','AbortError');
  }
  const response=await invokeTrial(permit.permissionId,body,active.signal,ack.value,previous.value||undefined,
   mcpInitialized.value?protocol.value:undefined,subscription,()=>{started=performance.now()});
  if(active!==controller){await response.body?.cancel();return}
  if(active.signal.aborted){await response.body?.cancel();throw new DOMException('Cancelled','AbortError')}
  callId.value=response.headers.get('X-Platform-Call-Id')||'';
  status.value='HTTP '+response.status;
  const cursor=subscribe&&response.ok&&/^text\/event-stream(?:;|$)/i.test(response.headers.get('Content-Type')||'')
   ? mcpSseCursor(value=>{lastEventId.value=value}) : undefined;
  if(subscribe&&response.ok&&!cursor){
   await response.body?.cancel();
   throw new Error('服务未返回事件流。');
  }
  const reader=response.body?.getReader(),decoder=new TextDecoder();
  if(reader){
   while(true){
    const part=await reader.read();
    if(active!==controller)return;
    if(part.done)break;
    if(part.value?.byteLength&&started!==undefined){
     currentTiming.firstBodyMs??=performance.now()-started;
     currentTiming.responseBytes=(currentTiming.responseBytes??0)+part.value.byteLength;
    }
    const text=decoder.decode(part.value,{stream:true});
    cursor?.(text);
    const remaining=Math.max(0,2*1024*1024-output.value.length);
    output.value+=text.slice(0,remaining);
    if(text.length>remaining)truncated=true;
   }
   const finalText=decoder.decode();cursor?.(finalText);
   if(output.value.length+finalText.length>2*1024*1024)truncated=true;
   output.value+=finalText.slice(0,Math.max(0,2*1024*1024-output.value.length));
  }
  if(timing.value===currentTiming)responseComplete.value=true;
  currentTiming.responseBytes??=0;
  if(!response.ok){
   status.value='请求失败 · HTTP '+response.status;
   error.value=subscribe&&response.status===405?'此服务没有开放事件订阅。':response.status===401?'服务拒绝鉴权；刚完成准备时配置可能仍在传播，请核对后手动重试。':'未自动重试；请查看响应和调用记录。';
   return;
  }
  status.value=(subscribe?'订阅已结束':'请求完成')+' · HTTP '+response.status;
  if(initialize&&callId.value){
   const sessionState=response.headers.get('X-Platform-Mcp-Session-State');
   if(sessionState==='unavailable'){
    error.value='会话暂未保存，请重新初始化。';
    return;
   }
   const negotiated=!truncated&&mcpTrialResult(output.value,requestId,response.headers.get('Content-Type')||'')?.protocolVersion;
   if(typeof negotiated==='string'&&negotiated){
    protocol.value=negotiated;
    mcpInitialized.value=true;
    if(sessionState==='bound')previous.value=callId.value;
   }else error.value='未收到有效的初始化结果，请查看响应后重试。';
  }
  if(listTools){
   const found=!truncated&&mcpTrialTools(mcpTrialResult(output.value,requestId,response.headers.get('Content-Type')||''));
   if(!found){error.value='无法从响应中读取工具列表，请查看原始响应。';return}
   discovery.value=found;
   if(found.tools.length)advanced.value=false;
  }
  if(isMcp&&method==='tools/call'&&!truncated){
   const result=mcpTrialResult(output.value,requestId,response.headers.get('Content-Type')||'');
   if(!result||result.isError===true){status.value='工具未返回成功结果 · HTTP '+response.status;error.value='服务未返回成功的工具结果，请查看响应和调用记录。'}
  }
 }catch(e){
  if(active!==controller)return;
  const stopped=active.signal.aborted;
  status.value=stopped?'已停止读取，后台执行结果请查调用记录':'调用未完成';
  error.value=stopped?'停止不保证上游停止执行，已有实际用量仍可能计费。':errorMessage(e);
 }finally{if(started!==undefined)currentTiming.durationMs=performance.now()-started;if(active===controller)running.value=false}
}
async function file(e:Event){const generation=selectionGeneration;const f=(e.target as HTMLInputElement).files?.[0];if(!f)return;if(f.size>Math.floor((r.data.value?.policy.maxRequestBytes||1048576)*.7)){error.value='文件编码后可能超过当前试用请求上限，请缩小文件。';return}try{const data=await new Promise<string>((resolve,reject)=>{const reader=new FileReader();reader.onerror=reject;reader.onload=()=>resolve(String(reader.result).split(',')[1]);reader.readAsDataURL(f)});if(generation!==selectionGeneration)return;input.value=JSON.stringify({...JSON.parse(input.value),file:data,fileType:f.type==='application/pdf'?0:1},null,2)}catch{error.value='无法读取文件或现有请求JSON无效。'}}onUnmounted(()=>{selectionGeneration++;controller?.abort();controller=undefined;input.value='';output.value=''});
</script>
<template>
  <RemoteState :loading="catalog.loading.value" :error="catalog.error.value" @retry="loadTrial(true)">
    <template v-if="displayCatalog">
      <section v-if="trialChoices.length>1" class="panel trial-interface-picker" aria-label="试用接口">
        <label class="field" for="trial-interface">当前试用接口</label>
        <select id="trial-interface" :value="selectedInterface?.interfaceId||''" @change="switchInterface">
          <option v-if="!selectedInterface" value="" disabled>请选择接口</option>
          <option v-for="(item,index) in trialChoices" :key="item.interfaceId" :value="item.interfaceId">
            {{interfaceChoiceLabel({...item,logicalModel:item.logicalModel||item.callGuide?.model||undefined},index)}}{{item.canTrial===false?'（暂不可试用）':''}}
          </option>
        </select>
        <p class="small muted">切换接口后重新开始试用，不沿用上一接口的请求和会话。</p>
      </section>
      <RouterLink v-if="!selectedInterface" :to="'/capabilities/'+cap">返回能力详情</RouterLink>
<RemoteState :loading="r.loading.value" :error="r.error.value" @retry="loadTrial(true)"><template v-if="r.data.value?.iface.interfaceId===iface">
<ModelTrial v-if="['MODEL','OPENAI_RESPONSES'].includes(r.data.value.iface?.protocol)" :key="cap + ':' + iface + ':' + r.data.value.policy.revisionId"
 :name="r.data.value.cap.name" :capability-id="cap" :interface-id="iface" :policy="r.data.value.policy" :guide="callGuide" />
<ContractTrial v-else-if="callGuide&&formProtocols.includes(r.data.value.iface?.protocol)" :key="cap+':'+iface+':'+r.data.value.policy.revisionId"
 :name="r.data.value.cap.name" :protocol="r.data.value.iface.protocol" :label="r.data.value.iface.protocolLabel"
 :capability-id="cap" :interface-id="iface" :policy="r.data.value.policy" :guide="callGuide"/>
<template v-else-if="r.data.value.iface?.protocol==='OPENAI_REALTIME'">
  <div class="head"><div><h1>{{r.data.value.cap.name}}</h1><p v-if="callGuide?.model" class="muted small">调用模型 <code>{{callGuide.model}}</code></p></div></div>
  <WebSocketTrial :key="cap + ':' + iface + ':' + r.data.value.policy.revisionId" :capability-id="cap" :interface-id="iface" realtime
    :available="r.data.value.policy.enabled&&r.data.value.policy.invocationAvailable" :side-effect="r.data.value.policy.sideEffect"/>
</template>
<template v-else><div class="head"><div><h1>接口试用 · {{r.data.value.cap.name}}</h1><p class="muted">{{r.data.value.iface?.path}} · 真实上游调用，可能产生实际费用。</p></div></div><div v-if="!r.data.value.policy.enabled||!r.data.value.policy.invocationAvailable" class="notice warn">当前接口暂不可试用。</div><div v-if="r.data.value.iface?.protocol==='HTTP'" class="tabs" aria-label="试用方式">
<button type="button" :class="{active:!webSocketMode}" :aria-pressed="!webSocketMode" @click="webSocketMode=false">HTTP 请求</button>
<button type="button" :class="{active:webSocketMode}" :aria-pressed="webSocketMode" :disabled="running" @click="webSocketMode=true">WebSocket 连接</button>
</div>
<WebSocketTrial v-if="webSocketMode" :key="cap + ':' + iface + ':' + r.data.value.policy.revisionId" :capability-id="cap" :interface-id="iface"
 :available="r.data.value.policy.enabled&&r.data.value.policy.invocationAvailable" :side-effect="r.data.value.policy.sideEffect" />
<div v-else class="split"><section class="panel"><h2>请求</h2>
<label v-if="r.data.value.policy.sideEffect" class="check"><input v-model="ack" type="checkbox" :disabled="running">我确认此调用可能产生业务副作用</label>
<template v-if="r.data.value.iface?.protocol==='MCP_STREAMABLE_HTTP'">
  <p class="small muted">先初始化，再列出工具。选好工具并填完参数后，点击「调用工具」才会发起业务请求。</p>
  <div class="toolbar">
    <button :disabled="running||!canSend" @click="mcpAction('initialize')">初始化</button>
    <button :disabled="running||!canSend||!mcpInitialized" @click="mcpAction('notifications/initialized')">初始化通知</button>
    <button :disabled="running||!canSend||!mcpInitialized" @click="mcpAction('tools/list')">列出工具</button>
  </div>
  <p class="small muted">{{ previous?'会话已建立。若此服务要求初始化通知，请先发送通知。':mcpInitialized?'已初始化，此接口无需保留会话':'请先初始化接口' }}</p>
  <McpTrialToolForm v-if="discovery?.tools.length" :tools="discovery.tools" :has-more="discovery.hasMore" :disabled="!canSend" :running="running"
    @invoke="invokeTool" @advanced="openToolRequest"/>
  <p v-else-if="discovery" class="muted">{{ discovery.hasMore ? '当前页没有工具，可在高级请求中继续查询。' : '此接口没有返回可试用的工具。' }}</p>
  <button type="button" :aria-expanded="advanced" aria-controls="trial-raw-request" @click="advanced=!advanced">高级请求（JSON）</button>
</template>
<div v-if="r.data.value.iface?.protocol!=='MCP_STREAMABLE_HTTP'||advanced" id="trial-raw-request">
  <label class="field">JSON请求<textarea v-model="input" :disabled="running" style="min-height:300px" spellcheck="false"></textarea></label>
  <label v-if="['HTTP','OCR'].includes(r.data.value.iface?.protocol||'')" class="field">把文件Base64放入file字段（不会自动发送）<input type="file" accept="application/pdf,image/*" :disabled="running" @change="file"></label>
  <div class="actions"><button class="primary" :disabled="running||!canSend" @click="send()">发送请求</button></div>
</div>
<CallGuideDetails v-if="callGuide?.parameters.length" :guide="callGuide"/>
<p class="error" role="alert">{{error}}</p>
<div class="actions"><button :disabled="!running" @click="controller?.abort()">停止</button></div>
<div v-if="r.data.value.iface?.protocol==='MCP_STREAMABLE_HTTP'&&previous" class="actions" aria-label="MCP 事件订阅">
<button :disabled="running||!r.data.value.policy.invocationAvailable||(r.data.value.policy.sideEffect&&!ack)" @click="send(true)">开始订阅</button>
<button :disabled="running||!lastEventId||!r.data.value.policy.invocationAvailable||(r.data.value.policy.sideEffect&&!ack)" @click="send(true,true)">从上次事件继续</button>
</div></section><section class="panel"><h2>响应</h2><span class="tag">{{status}}</span><PerformanceFacts :timing="timing" trial :complete="responseComplete" /><pre style="min-height:300px">{{output||'等待调用结果。'}}</pre><p class="small muted">页面最多展示约2MiB文本，完整原文由后台异步记录。</p><RouterLink v-if="callId" target="_blank" rel="noopener" title="在新标签页打开" :to="{path:'/calls/'+callId,query:{receipt:'1'}}">查看本次调用记录</RouterLink></section></div></template></template></RemoteState>    </template>
  </RemoteState>
</template>
<style scoped>
.trial-interface-picker { max-width: 1200px; margin: 0 auto 16px; padding: 12px 16px; }
.trial-interface-picker .field { margin: 0 0 4px; }
.trial-interface-picker select { width: min(100%, 680px); }
.trial-interface-picker p { margin: 6px 0 0; }
</style>
