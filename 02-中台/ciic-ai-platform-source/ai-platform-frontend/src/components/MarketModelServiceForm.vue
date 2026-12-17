<script setup lang="ts">
import { ref, useId, watch } from 'vue';
import { api, errorMessage } from '../api';
import { upstreamAuthModes } from '../upstream-auth-copy';
import Modal from './Modal.vue';

type AddressMode='BASE_URL'|'ENDPOINT';
const props=defineProps<{initial?:{name:string;url:string;authMode:string;addressMode?:AddressMode}}>();
const emit=defineEmits<{close:[];saved:[]}>();
const formId=useId();
const name=ref(props.initial?.name||''),url=ref(props.initial?.url||'');
const addressMode=ref<AddressMode>(props.initial?.addressMode||'BASE_URL');
const authMode=ref(props.initial?.authMode||'GATEWAY_ONLY'),credential=ref('');
const busy=ref(false),error=ref('');
let idem:string|undefined;
watch([name,url,addressMode,authMode,credential],()=>{idem=undefined},{flush:'sync'});
async function save(){
 if(busy.value)return;
 busy.value=true;error.value='';
 try{
  const token=authMode.value==='FIXED_UPSTREAM_CREDENTIAL'?credential.value.trim().replace(/^Bearer(?:\s+|$)/i,''):undefined;
  if(authMode.value==='FIXED_UPSTREAM_CREDENTIAL'&&(!token||/\s/.test(token)))throw Error('请填写有效的固定上游 Key。');
  const result=await api<{state:string;upstreamId?:string}>('/platform/gateway/configurations/market-model-services',{
   method:'POST',idem:idem??=crypto.randomUUID(),body:{name:name.value.trim(),url:url.value.trim(),addressMode:addressMode.value,authMode:authMode.value,credential:token},
  });
  if(result.state!=='SUCCEEDED'||!result.upstreamId)throw Error('尚未确认模型服务接入，请刷新列表核对。');
  credential.value='';emit('saved');
 }catch(e){error.value=errorMessage(e)}finally{busy.value=false}
}
</script>
<template>
 <Modal :title="initial?'复制模型服务接入':'新增模型服务'" @close="!busy&&emit('close')">
  <form :id="formId" @submit.prevent="save">
   <fieldset :disabled="busy">
    <p class="muted">适用于 OpenAI 兼容接口。保存后会创建 Higress AI 服务提供者；能力发布时会创建 AI 路由。</p>
    <label class="field">服务名称<input v-model="name" maxlength="100" required placeholder="例如 集团 MaaS 平台"></label>
    <label class="field">地址填写方式<select v-model="addressMode"><option value="BASE_URL">Base URL</option><option value="ENDPOINT">完整接口地址</option></select></label>
    <label class="field">服务地址<input v-model="url" type="url" maxlength="2048" required :placeholder="addressMode==='BASE_URL'?'https://maas.example.com/v1':'https://maas.example.com/v1/chat/completions'"></label>
    <label class="field">上游鉴权<select v-model="authMode" @change="credential=''"><option v-for="mode in upstreamAuthModes" :key="mode.value" :value="mode.value">{{mode.label}}</option></select><small>{{upstreamAuthModes.find(mode=>mode.value===authMode)?.help}}</small></label>
    <label v-if="authMode==='FIXED_UPSTREAM_CREDENTIAL'" class="field">固定上游 Key<input v-model="credential" type="password" required maxlength="4089" autocomplete="new-password"></label>
   </fieldset>
   <p v-if="error" class="error" role="alert">{{error}}</p>
  </form>
  <template #footer><button type="submit" class="primary" :form="formId" :disabled="busy">{{busy?'正在保存…':'保存服务'}}</button></template>
 </Modal>
</template>
<style scoped>
fieldset { border:0; padding:0; min-width:0; margin:0; }
</style>
