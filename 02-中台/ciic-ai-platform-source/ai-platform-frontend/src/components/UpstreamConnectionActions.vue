<script setup lang="ts">
import {computed,ref,watch} from 'vue';
import {api,command,errorMessage} from '../api';
import {abortableDelay} from '../operation-tracking';
import {notify} from '../state';
import {serviceKeyCredential} from '../service-key';
import Modal from './Modal.vue';

type Connection={
 upstreamId:string;name:string;authMode:string;hasCredential?:boolean|number;
 archived?:boolean|number;version:number;
 serviceKeyState?:string;serviceKeyIssue?:string;
};
const props=defineProps<{upstream:Connection; keyOnly?:boolean}>();
const emit=defineEmits<{saved:[connection:Connection]}>();
const action=ref<'key'|'archive'|'restore'>();
const credential=ref(''),error=ref(''),busy=ref(false);
const keyLabel=computed(()=>props.upstream.hasCredential?'更换上游签发的试用 Key':'登记上游签发的试用 Key');
const title=computed(()=>action.value==='key'?keyLabel.value:action.value==='archive'?'归档接入':'恢复接入');
const changing=computed(()=>['INSTALLING','VERIFYING','REVERTING','DRAINING'].includes(props.upstream.serviceKeyState||''));
const keyFailure=computed(()=>{
 const reason=props.upstream.serviceKeyIssue||'';
 const status=/^TRIAL_UPSTREAM_HTTP_(\d{3})$/.exec(reason)?.[1];
 if(status)return '上游校验返回 HTTP '+status+'，试用继续使用原 Key。';
 if(reason==='SERVICE_KEY_CONFLICT')return '新 Key 已登记为其他身份，试用继续使用原 Key。';
 return '未能通过上游校验，试用继续使用原 Key。';
});
const base=computed(()=>'/upstreams/'+encodeURIComponent(props.upstream.upstreamId));

watch(()=>[props.upstream.serviceKeyState,props.upstream.serviceKeyIssue],([phase],_previous,onCleanup)=>{
 if(!phase||!['INSTALLING','VERIFYING','REVERTING','DRAINING'].includes(phase))return;
 const controller=new AbortController();
 onCleanup(()=>controller.abort());
 void (async()=>{
  while(!controller.signal.aborted){
   try{
    await abortableDelay(2000,controller.signal);
    const value=await api<Connection>(base.value,{signal:controller.signal});
    if(value.serviceKeyState!==phase||value.serviceKeyIssue!==props.upstream.serviceKeyIssue){
     emit('saved',value);
     return;
    }
   }catch{if(controller.signal.aborted)return;}
  }
 })();
},{immediate:true});

function open(next:'key'|'archive'|'restore'){
 credential.value='';error.value='';action.value=next;
}
function close(){
 if(busy.value)return;
 credential.value='';action.value=undefined;
}
async function save(){
 if(busy.value||!action.value)return;
 const mode=action.value;
 busy.value=true;error.value='';
 try{
  const key=mode==='key'?serviceKeyCredential(credential.value):null;
  if(mode==='key'&&!key)throw new Error('请填写上游签发的试用 Key。');
  const saved=mode==='key'
   ?await command<Connection>(base.value+'/service-key',{credential:key},props.upstream.version,'PUT')
   :await command<Connection>(base.value+'/'+mode,{},props.upstream.version);
  credential.value='';action.value=undefined;
  const messages={key:saved.serviceKeyState==='INSTALLING'?'已保存，正在确认新 Key 生效。':'上游签发的试用 Key 已保存。',archive:'接入已归档，可在历史版本中恢复。',restore:'接入已恢复，可以在能力接口中选用。'};
  notify(messages[mode]);
  emit('saved',saved);
 }catch(e){error.value=errorMessage(e)}
 finally{busy.value=false}
}
</script>

<template>
 <div class="connection-actions">
  <button v-if="!upstream.archived&&upstream.authMode==='PASS_THROUGH'" :disabled="changing" type="button" @click="open('key')">{{keyLabel}}</button>
  <template v-if="!keyOnly">
   <button v-if="upstream.archived" type="button" @click="open('restore')">恢复接入</button>
   <button v-else :disabled="changing" type="button" @click="open('archive')">归档接入</button>
  </template>
 </div>
 <small v-if="upstream.serviceKeyState==='INSTALLING'" role="status">
  {{upstream.serviceKeyIssue?'仍在确认新 Key，试用继续使用当前凭据。':'正在切换上游签发的试用 Key'}}
 </small>
 <small v-else-if="upstream.serviceKeyState==='VERIFYING'" role="status">正在向试用上游校验新 Key，试用继续使用原 Key。</small>
 <small v-else-if="upstream.serviceKeyState==='DRAINING'" role="status">新试用已用新 Key，等待旧试用完成。</small>
 <small v-else-if="upstream.serviceKeyState==='FAILED'||upstream.serviceKeyState==='REVERTING'" role="alert">{{keyFailure}}</small>
 <Modal v-if="action" :title="title" @close="close">
  <form @submit.prevent="save">
   <p><strong>{{upstream.name}}</strong></p>
   <template v-if="action==='key'">
    <label class="field">新的上游签发的试用 Key
     <input v-model="credential" aria-label="新的上游签发的试用 Key" type="password" required maxlength="263" autocomplete="new-password" placeholder="粘贴上游签发的试用 Key">
     <small>保存后自动切换。已开始的试用继续运行，切换后的新试用使用新 Key。正式调用仍透传调用者的凭据。</small>
    </label>
   </template>
   <p v-else-if="action==='archive'">从可选接入中移除，历史修订仍可查看。重新使用前可在「接入草稿与历史版本」恢复。</p>
   <p v-else>恢复后可在配置接口时选用此接入。</p>
   <p v-if="error" class="error" role="alert">{{error}}</p>
   <div class="actions">
    <button type="button" :disabled="busy" @click="close">取消</button>
    <button :class="action==='archive'?'danger':'primary'" :disabled="busy">{{busy?'正在保存…':action==='key'?'保存上游签发的试用 Key':action==='archive'?'确认归档':'确认恢复'}}</button>
   </div>
  </form>
 </Modal>
</template>

<style scoped>
.connection-actions{display:flex;flex-wrap:wrap;align-items:center;gap:6px;margin:6px 0}
.connection-actions button{font-size:12px;padding:4px 8px;min-height:26px}
</style>
