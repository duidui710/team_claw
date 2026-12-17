<script lang="ts">
export function routeModelValue(upstream:any,logicalName:string){return String(upstream.modelMapping?.[logicalName]??upstream.modelMapping?.['*']??'')}
export function updateRouteModel(upstream:any,logicalName:string,value:string){return {...upstream,modelMapping:{...(upstream.modelMapping||{}),[logicalName]:value}}}
export function renameRouteModels(upstreams:any[],oldName:string,newName:string){
 return upstreams.map(upstream=>{
  const mapping={...(upstream.modelMapping||{})};
  if(oldName!==newName&&Object.prototype.hasOwnProperty.call(mapping,oldName)){
   if(Object.prototype.hasOwnProperty.call(mapping,newName))throw new Error('新的调用模型名称已存在映射，请先核对模型名称，避免覆盖其他映射。');
   mapping[newName]=mapping[oldName];delete mapping[oldName];
  }
  return {...upstream,modelMapping:mapping};
 });
}
</script>
<script setup lang="ts">
import {ref} from 'vue';import {api,command,errorMessage} from '../api';import {notify} from '../state';import Modal from './Modal.vue';import AiRouteFields from './AiRouteFields.vue';import AccessPolicyFields from './AccessPolicyFields.vue';import McpRouteFields from './McpRouteFields.vue';import RoutePolicyFields from './RoutePolicyFields.vue';import {validateTargets} from './configurationFields';
const props=defineProps<{name:string,kind:string}>(),emit=defineEmits<{saved:[]}>();const show=ref(false),loading=ref(false),saving=ref(false),error=ref(''),view=ref<any>(),config=ref<any>(),hosts=ref(''),providers=ref<any[]>([]);
const services=ref<any[]>([]),aiFields=ref<any>();
const base=()=>'/platform/gateway/configurations/'+props.kind+'/'+encodeURIComponent(props.name);
async function open(){show.value=true;loading.value=true;error.value='';try{view.value=await api(base());config.value=JSON.parse(JSON.stringify(view.value.editableConfiguration));hosts.value=(config.value.domains||[]).join('\n');if(props.kind==='ai-routes')providers.value=(await api('/platform/gateway/configurations/ai-providers')).items;else services.value=(await api('/platform/gateway/configurations/services')).items}catch(e){error.value=errorMessage(e)}finally{loading.value=false}}
async function wait(op:any){if(!op?.operationId||op.state==='SUCCEEDED')return;for(let n=0;n<600;n++){const result=await api('/capability-operations/'+op.operationId);if(result.state==='SUCCEEDED')return;if(['FAILED','BLOCKED','CANCELLED','ROLLBACK_REQUESTED','ROLLING_BACK'].includes(result.state))throw new Error('配置未生效，请查看操作状态。');await new Promise(resolve=>setTimeout(resolve,500))}throw new Error('配置仍在处理，请刷新列表查看结果，避免重复提交。')}
async function save(){saving.value=true;error.value='';try{config.value.domains=hosts.value.split(/[\n,]/).map(x=>x.trim()).filter(Boolean);if(props.kind==='ai-routes'){aiFields.value?.validate();validateTargets(config.value.upstreams||[],'模型实例')}else validateTargets(config.value.services||[]);const op=await command(base(),{configuration:config.value},view.value.configurationVersion,'PUT');await wait(op);show.value=false;notify('配置已生效。');emit('saved')}catch(e){error.value=errorMessage(e)}finally{saving.value=false}}
</script>
<template><button @click="open">编辑接口</button><Modal v-if="show" :title="(kind==='ai-routes'?'模型接口':'MCP接口')+' · '+name" @close="show=false"><p v-if="loading">正在读取实际配置…</p><form v-else-if="config" @submit.prevent="save"><p class="notice">编辑当前生效的接口配置。保存后等待结果确认。</p><label class="field">访问域名（留空匹配任意域名）<textarea v-model="hosts" rows="2" placeholder="每行一个域名"/></label><AiRouteFields v-if="kind==='ai-routes'" ref="aiFields" v-model="config" :providers="providers" :managed="!!view.managed"/><McpRouteFields v-else v-model="config" :name="name" :services="services" :managed="!!view.managed"/><AccessPolicyFields v-if="kind==='ai-routes'" v-model="config.authConfig" :managed="!!view.managed"/><RoutePolicyFields v-model="config" :providers="providers"/><p v-if="error" class="error" role="alert">{{error}}</p><button class="primary" :disabled="saving">{{saving?'正在生效…':'保存并生效'}}</button></form><p v-else-if="error" class="error" role="alert">{{error}}</p></Modal></template>
