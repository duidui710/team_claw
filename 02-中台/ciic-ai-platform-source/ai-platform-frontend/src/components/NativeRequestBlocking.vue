<script setup lang="ts">
import {computed,ref} from 'vue';
import {exactUrlUnavailableMessage,exactUrlsNeedSubstring,readRequestBlocking,requestBlockingUpdateInput,type RequestBlockingFields} from '../nativeRequestBlocking';
import {useNativeRoutePolicyEditor} from '../nativeRoutePolicyEditor';
import Modal from './Modal.vue';
import NativePolicyLocation from './NativePolicyLocation.vue';

const props=defineProps<{target:string}>();
const emit=defineEmits<{saved:[]}>();
const enabled=ref(false),urls=ref(''),exactUrls=ref(''),message=ref<string|null>(null),headers=ref(''),bodies=ref(''),status=ref(''),caseSensitive=ref<RequestBlockingFields['caseSensitive']>('default');
const {show,loading,saving,saved,error,view,open,save,close}=useNativeRoutePolicyEditor('request-block',()=>props.target,configuration=>{
  const fields=readRequestBlocking(configuration);
  enabled.value=fields.enabled;urls.value=fields.urls;exactUrls.value=fields.exactUrls;message.value=fields.message;headers.value=fields.headers;bodies.value=fields.bodies;
  status.value=fields.status;caseSensitive.value=fields.caseSensitive;
},()=>emit('saved'));
const exactBlockingUnavailable=computed(()=>enabled.value&&exactUrlsNeedSubstring(exactUrls.value,urls.value));
function submit(){
 if(exactBlockingUnavailable.value)return;
 return save(current=>requestBlockingUpdateInput(current,{
  enabled:enabled.value,urls:urls.value,exactUrls:exactUrls.value,message:message.value,
  headers:headers.value,bodies:bodies.value,status:status.value,caseSensitive:caseSensitive.value,
 }));
}
</script>

<template>
 <button @click="open">配置请求屏蔽</button>
 <Modal v-if="show" title="请求屏蔽" @close="close">
  <p class="notice">仅对当前接口生效。请求命中 URL、请求头或正文规则时会被屏蔽；启停会影响此接口的全部屏蔽规则。存在全局或组合规则时，请使用高级策略配置。</p>
  <p v-if="loading">正在读取当前规则…</p>
  <form v-else-if="view" @submit.prevent="submit">
   <NativePolicyLocation :resource="view.nativeResource"/>
   <fieldset :disabled="saving||saved||!view.editable">
    <label class="check"><input v-model="enabled" type="checkbox">启用请求屏蔽</label>
    <p v-if="exactBlockingUnavailable" class="notice warn" role="status">{{ exactUrlUnavailableMessage }} 请移除精确匹配项或停用这条规则后再保存。</p>
    <label class="field">屏蔽 URL 包含的内容（每行一条）<textarea v-model="urls" rows="5" placeholder="例如 /admin"/></label>
    <label class="field">屏蔽精确 URL（每行一条）<textarea v-model="exactUrls" rows="3" placeholder="例如 /admin?mode=debug"/></label>
    <p class="small muted">填写以 / 开头的原始请求路径，可带查询参数。「URL 包含」和「URL 精确匹配」各自匹配，命中任意一项即拦截。</p>
    <label class="field">屏蔽请求头包含的内容（每行一条）<textarea v-model="headers" rows="3" placeholder="例如 X-Blocked 或不允许的值"/></label>
    <label class="field">屏蔽请求正文包含的内容（每行一条）<textarea v-model="bodies" rows="3" placeholder="例如不允许的关键词"/></label>
    <label class="field">拦截时返回的状态码<input v-model="status" type="number" min="100" max="599" placeholder="留空使用默认值 403"></label>
    <label class="check"><input type="checkbox" :checked="message!==null" @change="message=($event.target as HTMLInputElement).checked?'':null">自定义拦截响应正文</label>
    <label v-if="message!==null" class="field">响应正文<textarea v-model="message" rows="3" maxlength="4096"/></label>
    <label class="field">匹配大小写<select v-model="caseSensitive"><option value="default">使用默认值（区分）</option><option value="yes">区分大小写</option><option value="no">不区分大小写</option></select></label>
    <button type="submit" class="primary" :disabled="exactBlockingUnavailable">{{saving?'正在保存…':'保存规则'}}</button>
   </fieldset>
  </form>
  <p v-if="saved" class="notice" role="status">{{ saving?'规则已保存，正在回读网关配置…':view?'已保存并回读网关配置。':'规则已保存。' }} <button @click="open" :disabled="saving">读取最新规则</button></p>
  <p v-if="error" class="error" role="alert">{{error}}</p>
 </Modal>
</template>
<style scoped>fieldset{border:0;padding:0;min-width:0}</style>
