<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue';
import { command, errorMessage, invokeTrial } from '../api';
import { parameterValue, type PublishedCallGuide } from '../published-call-guide';

const props = defineProps<{
  name:string; protocol:string; label:string; capabilityId:string; interfaceId:string;
  guide:PublishedCallGuide;
  policy:{ enabled:boolean; invocationAvailable:boolean; sideEffect:boolean; maxRequestBytes:number };
}>();
const rerank=computed(()=>props.protocol.endsWith('_RERANK'));
const speech=computed(()=>props.protocol==='OPENAI_SPEECH');
const embedding=computed(()=>props.protocol==='OPENAI_EMBEDDINGS');
const image=computed(()=>props.protocol.startsWith('OPENAI_IMAGE_'));
const fields=computed(()=>props.guide.parameters.filter(field=>field.trialControl&&field.location==='BODY'));
const values=ref<Record<string,string>>(Object.fromEntries(fields.value.map(field=>[field.name,String(field.trialDefault??'')])));
const files=ref<Record<string,File|undefined>>({});
const acknowledged=ref(false);
const busy=ref(false), error=ref(''), callId=ref(''), duration=ref<number>(), audio=ref('');
const result=ref<Record<string,any>>();
const submittedDocuments=ref<string[]>([]);
const ready=computed(()=>props.policy.enabled&&props.policy.invocationAvailable);
let active:AbortController|undefined;

function clearResult() {
  if(audio.value) URL.revokeObjectURL(audio.value);
  audio.value=''; result.value=undefined; callId.value=''; duration.value=undefined;
}
function encodedFile(value:File) {
  if(value.size>Math.floor(props.policy.maxRequestBytes*.70))throw Error('文件超过试用上限。');
  return new Promise<{base64:string;mediaType:string}>((resolve,reject)=>{
    const reader=new FileReader();
    reader.onerror=()=>reject(Error('无法读取文件。'));
    reader.onload=()=>{
      const raw=String(reader.result);
      const comma=raw.indexOf(',');
      const suffix=value.name.split('.').pop()?.toLowerCase();
      const mime: Record<string,string> = {wav:'audio/wav',mp3:'audio/mpeg',m4a:'audio/mp4',png:'image/png',
        jpg:'image/jpeg',jpeg:'image/jpeg',webp:'image/webp',flac:'audio/flac',ogg:'audio/ogg',webm:'audio/webm'};
      resolve({base64:raw.slice(comma+1),mediaType:value.type||mime[suffix||'']||''});
    };
    reader.readAsDataURL(value);
  });
}
async function submit() {
  if(busy.value||!ready.value||props.policy.sideEffect&&!acknowledged.value)return;
  busy.value=true; error.value=''; clearResult();
  const controller=new AbortController();
  active=controller;
  let started:number|undefined;
  try {
    const input:Record<string,unknown>={};
    for(const field of fields.value){
      if(field.fixed){
        if(field.fixedValue!==undefined)input[field.name]=field.fixedValue;
        continue;
      }
      if(field.trialControl==='audio'||field.trialControl==='image'){
        const value=files.value[field.name];
        if(!value)throw Error('请选择'+field.label+'。');
        input[field.name]=await encodedFile(value);
        continue;
      }
      const value=values.value[field.name]?.trim()||'';
      const parsed=field.trialControl==='lines'||field.type==='array'
        ? value.split(/\r?\n/).map(line=>line.trim()).filter(Boolean) : value;
      if(!parsed.length&&field.required)throw Error('请填写'+field.label+'。');
      if(parsed.length)input[field.name]=parsed;
    }
    submittedDocuments.value=Array.isArray(input.documents)?input.documents:[];
    const payload=JSON.stringify(input);
    if(new TextEncoder().encode(payload).length>props.policy.maxRequestBytes)throw Error('请求超过试用上限。');
    const permission=await command<{permissionId:string}>('/trial-permissions',{
      capabilityId:props.capabilityId,interfaceId:props.interfaceId,
    });
    if(controller.signal.aborted) {
      await command('/trial-permissions/'+encodeURIComponent(permission.permissionId),undefined,undefined,'DELETE');
      return;
    }
    const response=await invokeTrial(permission.permissionId,payload,controller.signal,acknowledged.value,
      undefined,undefined,undefined,()=>{started=performance.now()});
    callId.value=response.headers.get('X-Platform-Call-Id')||'';
    if(!response.ok)throw Error('调用返回 HTTP '+response.status+'。');
    if(speech.value){
      const clip=await response.blob();
      if(!controller.signal.aborted)audio.value=URL.createObjectURL(clip);
    }else{
      const body=await response.json();
      if(!body||typeof body!=='object')throw Error('服务响应格式无效。');
      result.value=body;
    }
  }catch(failure){error.value=controller.signal.aborted?'已停止读取。':errorMessage(failure)}
  finally {
    if(started!==undefined)duration.value=Math.round(performance.now()-started);
    busy.value=false;
  }
}
function safeImage(item:{b64_json?:string;url?:string}) {
  if(typeof item?.b64_json==='string'&&/^[A-Za-z0-9+/=]+$/.test(item.b64_json))
    return 'data:image/png;base64,'+item.b64_json;
  return typeof item?.url==='string'&&/^https?:\/\//i.test(item.url)?item.url:undefined;
}
onBeforeUnmount(()=>{active?.abort();clearResult()});
</script>

<template>
  <div class="head"><div><h1>{{ name }}</h1><p v-if="guide.model" class="small muted">调用模型 <code>{{ guide.model }}</code></p></div></div>
  <p v-if="!ready" class="notice">此接口暂未开放网页试用。</p>
  <div v-else class="split">
    <section class="panel">
      <h2>{{ label }}</h2>
      <form @submit.prevent="submit">
        <label v-for="field in fields" :key="field.name" class="field">{{ field.label }}
          <input v-if="field.fixed" :value="field.fixedValue===undefined?'由接口指定':parameterValue(field.fixedValue)" readonly>
          <input v-else-if="field.trialControl==='audio'||field.trialControl==='image'" type="file"
            :accept="field.trialControl==='image'?'image/png,image/jpeg,image/webp':'audio/*,video/mp4,video/webm'"
            :required="field.required" :disabled="busy" @change="files[field.name]=($event.target as HTMLInputElement).files?.[0]">
          <select v-else-if="Array.isArray(field.constraints.enum)" v-model="values[field.name]" :required="field.required" :disabled="busy">
            <option value="">请选择</option>
            <option v-for="choice in field.constraints.enum" :key="String(choice)" :value="String(choice)">{{ parameterValue(choice) }}</option>
          </select>
          <input v-else-if="field.name==='voice'" v-model="values[field.name]" :required="field.required" :disabled="busy">
          <textarea v-else v-model="values[field.name]" rows="4" :placeholder="field.trialControl==='lines'?'每行一条':undefined"
            :required="field.required" :disabled="busy"></textarea>
        </label>
        <label v-if="policy.sideEffect" class="check"><input v-model="acknowledged" type="checkbox">我确认本次调用可能产生业务副作用</label>
        <div class="actions">
          <button type="submit" class="primary" :disabled="busy||policy.sideEffect&&!acknowledged">发送</button>
          <button v-if="busy" type="button" @click="active?.abort()">停止读取</button>
        </div>
      </form>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
    </section>
    <section class="panel" aria-label="试用结果">
      <h2>结果</h2>
      <p v-if="busy" role="status">正在等待响应</p>
      <audio v-if="audio" controls :src="audio"></audio>
      <ol v-else-if="rerank&&Array.isArray(result?.results)" class="ranked">
        <li v-for="(item,index) in result.results" :key="index">
          <strong>{{ submittedDocuments[item.index] ?? item.document?.text ?? '文档 '+item.index }}</strong>
          <small v-if="typeof item.relevance_score==='number'">相关性 {{ item.relevance_score.toFixed(4) }}</small>
        </li>
      </ol>
      <template v-else-if="embedding&&Array.isArray(result?.data)">
        <p v-for="(item,index) in result.data" :key="index">
          <span v-if="Array.isArray(item.embedding)">{{ item.embedding.length }} 维向量</span>
          <code>{{ Array.isArray(item.embedding)?JSON.stringify(item.embedding.slice(0,8)):'已返回向量' }}</code>
        </p>
      </template>
      <div v-else-if="image&&Array.isArray(result?.data)" class="images">
        <template v-for="(item,index) in result.data" :key="index">
          <img v-if="safeImage(item)" :src="safeImage(item)" :alt="'图像结果 '+(Number(index)+1)">
        </template>
      </div>
      <p v-else-if="typeof result?.text==='string'" class="transcript">{{ result.text }}</p>
      <pre v-else-if="result">{{ JSON.stringify(result,null,2) }}</pre>
      <p v-if="duration!=null" class="muted">{{ duration.toLocaleString('zh-CN') }} ms</p>
      <RouterLink v-if="callId" target="_blank" rel="noopener" title="在新标签页打开" :to="{path:'/calls/'+callId,query:{receipt:'1'}}">查看本次调用记录</RouterLink>
    </section>
  </div>
</template>

<style scoped>
.images { display: grid; gap: 12px; grid-template-columns: repeat(auto-fit,minmax(140px,1fr)); }
.images img { max-width: 100%; height: auto; }
.ranked li { margin: 0 0 12px; }
.ranked small,.transcript { display: block; white-space: pre-wrap; }
code { margin-inline-start: 8px; overflow-wrap: anywhere; }
audio { max-width: 100%; }
</style>
