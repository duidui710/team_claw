<script setup lang="ts">
import {ref} from 'vue';
import {readCorsPolicy,corsPolicyFields,type CorsFields} from '../nativeCorsPolicy';
import {useNativeRoutePolicyEditor} from '../nativeRoutePolicyEditor';
import Modal from './Modal.vue';
import NativePolicyLocation from './NativePolicyLocation.vue';
const props=defineProps<{target:string}>();
const emit=defineEmits<{saved:[]}>();
const fields=ref<CorsFields>({enabled:false,origins:'',originPatterns:'',methods:'',headers:'',exposeHeaders:'',allowCredentials:'default',maxAge:''});
const {show,loading,saving,saved,error,view,open,save,close}=useNativeRoutePolicyEditor('cors',()=>props.target,
  configuration=>{fields.value=readCorsPolicy(configuration)},()=>emit('saved'));
</script>
<template>
 <button @click="open">配置跨域访问</button>
 <Modal v-if="show" title="跨域访问" @close="close">
  <p class="notice">控制浏览器从其他网站调用此接口。每行填写一项；留空使用默认设置。存在全局或组合规则时，请使用高级策略配置。</p>
  <p v-if="loading">正在读取当前规则…</p>
  <form v-else-if="view" @submit.prevent="save(() => corsPolicyFields(fields))">
   <NativePolicyLocation :resource="view.nativeResource"/>
   <fieldset :disabled="saving||saved||!view.editable">
   <label class="check"><input v-model="fields.enabled" type="checkbox">启用跨域访问</label>
   <label class="field">允许的网站来源（每行一条）<textarea v-model="fields.origins" rows="3" placeholder="例如 https://app.example.com"/></label>
   <label class="field">允许的网站来源模式（每行一条）<textarea v-model="fields.originPatterns" rows="3" placeholder="例如 https://*.example.com"/></label>
   <p v-if="fields.enabled &amp;&amp; !fields.origins.trim() &amp;&amp; !fields.originPatterns.trim()" class="notice warn">未指定来源时将使用默认规则，允许任意网站来源；如需限制访问，请填写允许的网站。</p>
   <label class="field">允许的请求方法（每行一条）<textarea v-model="fields.methods" rows="2" placeholder="例如 GET、POST，各占一行"/></label>
   <label class="field">允许的请求头（每行一条）<textarea v-model="fields.headers" rows="2" placeholder="例如 Content-Type、Authorization，各占一行"/></label>
   <label class="field">允许浏览器读取的响应头（每行一条）<textarea v-model="fields.exposeHeaders" rows="2" placeholder="例如 X-Request-Id"/></label>
   <label class="field">允许携带 Cookie 等凭据<select v-model="fields.allowCredentials"><option value="default">默认：不允许</option><option value="yes">允许</option><option value="no">不允许</option></select></label>
   <p v-if="fields.allowCredentials==='yes'" class="small muted">允许携带凭据时，若需匹配任意来源，请在来源模式中填写 *。</p>
   <label class="field">浏览器预检结果缓存时间（秒）<input v-model="fields.maxAge" type="number" min="0" max="2147483647" step="1" placeholder="留空使用默认值 86400"></label>
   <button class="primary">{{saving?'正在保存…':'保存规则'}}</button>
  </fieldset></form>
  <p v-if="saved" class="notice" role="status">{{ saving?'规则已保存，正在回读网关配置…':view?'已保存并回读网关配置。':'规则已保存。' }} <button @click="open" :disabled="saving">读取最新规则</button></p>
  <p v-if="error" class="error" role="alert">{{error}}</p>
 </Modal>
</template>
<style scoped>fieldset{border:0;padding:0;min-width:0}</style>
