<script setup lang="ts">
import {computed,ref,useId,watch} from 'vue';import {configurationField as get,setConfigurationField} from './configurationFields';
import AddressRows from './AddressRows.vue';
const model=defineModel<any>({required:true});const props=defineProps<{kind:string,creation?:boolean,providerAddressMode?:'BASE_URL'|'ENDPOINT'}>();const replaceTokens=ref(false),newTokens=ref<string[]>([]);
const initialTokens=JSON.parse(JSON.stringify(model.value.tokens??null));const hadTokens=Object.hasOwn(model.value,'tokens');watch(replaceTokens,value=>{if(!value&&!props.creation){newTokens.value=[];const restored={...model.value};if(hadTokens)restored.tokens=JSON.parse(JSON.stringify(initialTokens));else delete restored.tokens;model.value=restored}});
const providerUrlHelp=useId();
const providerUrlLabel=computed(()=>props.providerAddressMode==='BASE_URL'?'Base URL':props.providerAddressMode==='ENDPOINT'?'完整接口地址':'模型服务 URL');
const providerType=computed(()=>get(model.value,'type','openai'));const rawKeys=computed(()=>Object.keys(model.value.rawConfigs||{}).filter(k=>!['id','type','protocol','retryOnFailure','openaiCustomUrl','azureServiceUrl','apiTokens','platformDisplayName'].includes(k)));
function set(path:string,value:any){model.value=setConfigurationField(model.value,path,value)}
function text(event:Event){return (event.target as HTMLInputElement).value}
function type(value:string){set('type',value);set('rawConfigs.type',value)}
function tokens(values: string[]) {
  newTokens.value = values;
  set('tokens', values.map(value => value.replace(/^Bearer(?:\s+|$)/i, '')).filter(Boolean));
}
function validate(){
 if(replaceTokens.value&&!model.value.tokens?.length)throw Error('更换认证凭据时请至少填写一个 Token。');
}
defineExpose({validate});
</script>
<template><section v-if="kind==='ai-providers'"><div class="grid two"><label class="field">服务类型<select aria-label="服务类型" :value="providerType" @change="type(text($event))"><option value="openai">OpenAI 兼容 / 自建 MaaS</option><option value="dashscope">通义千问</option><option value="azure">Azure OpenAI</option><option value="deepseek">DeepSeek</option><option v-if="!['openai','dashscope','azure','deepseek'].includes(providerType)" :value="providerType">{{providerType}}</option></select></label><label class="field">接口协议<input aria-label="接口协议" :value="get(model,'protocol','openai/v1')" required placeholder="openai/v1" @input="set('protocol',text($event));set('rawConfigs.protocol',text($event))"></label></div><template v-if="providerType==='openai'">
 <slot name="provider-address-mode"/>
 <label class="field">
  {{providerUrlLabel}}
  <input :value="get(model,'rawConfigs.openaiCustomUrl')" :aria-label="providerUrlLabel" :aria-describedby="providerUrlHelp" type="url"
    :required="!!providerAddressMode"
    :placeholder="providerAddressMode==='BASE_URL'?'https://maas.example.com/v1':'https://maas.example.com/v1/chat/completions'"
    @input="set('rawConfigs.openaiCustomUrl',text($event))">
  <small :id="providerUrlHelp">{{providerAddressMode==='BASE_URL'
    ? '填到 API 前缀。具体接口路径根据 Chat、Embedding 等协议确定。'
    : providerAddressMode==='ENDPOINT' ? '填写该协议的完整调用地址，适用于单一接口。' : '自建 MaaS 填完整调用地址。'}}</small>
 </label>
</template><label v-if="providerType==='azure'" class="field">Azure 服务 URL<input :value="get(model,'rawConfigs.azureServiceUrl')" type="url" required @input="set('rawConfigs.azureServiceUrl',text($event))"></label><template v-if="!creation"><label class="check"><input v-model="replaceTokens" type="checkbox">更换模型服务认证凭据</label><AddressRows v-if="replaceTokens" label="新 Token" secret required :model-value="newTokens" @update:model-value="tokens"/></template><p v-if="get(model,'rawConfigs.retryOnFailure',false)" class="notice warn">当前服务启用了失败重试，请在运行策略中关闭后再使用，避免重复执行。</p><details v-if="rawKeys.length"><summary>服务专属参数</summary><label v-for="key in rawKeys" :key="key" class="field">{{key}}<input v-if="typeof model.rawConfigs[key]==='boolean'" type="checkbox" :checked="model.rawConfigs[key]" @change="set('rawConfigs.'+key,($event.target as HTMLInputElement).checked)"><input v-else-if="typeof model.rawConfigs[key]!=='object'" :type="/token|secret|password|key/i.test(key)?'password':typeof model.rawConfigs[key]==='number'?'number':'text'" :value="model.rawConfigs[key]" autocomplete="off" @input="set('rawConfigs.'+key,typeof model.rawConfigs[key]==='number'?Number(text($event)):text($event))"><p v-else class="small muted">此参数包含复杂结构，可在扩展配置中维护。</p></label></details></section></template>
<style scoped>details{margin:16px 0}summary{cursor:pointer;font-weight:600}</style>
