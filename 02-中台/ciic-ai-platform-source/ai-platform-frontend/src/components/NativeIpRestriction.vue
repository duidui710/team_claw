<script setup lang="ts">
import {ref} from 'vue';
import {readIpRestriction,ipRestrictionFields,type IpRestrictionFields} from '../nativeIpRestriction';
import {useNativeRoutePolicyEditor} from '../nativeRoutePolicyEditor';
import Modal from './Modal.vue';
import NativePolicyLocation from './NativePolicyLocation.vue';
const props=defineProps<{target:string}>();
const emit=defineEmits<{saved:[]}>();
const enabled=ref(false),sourceType=ref<IpRestrictionFields['sourceType']>('default'),headerName=ref(''),allow=ref(''),deny=ref(''),status=ref(''),message=ref('');
const {show,loading,saving,saved,error,view,open,save,close}=useNativeRoutePolicyEditor('ip-restriction',()=>props.target,configuration=>{
  const fields=readIpRestriction(configuration);
  enabled.value=fields.enabled;sourceType.value=fields.sourceType;headerName.value=fields.headerName;allow.value=fields.allow;
  deny.value=fields.deny;status.value=fields.status;message.value=fields.message;
},()=>emit('saved'));
function submit(){return save(()=>ipRestrictionFields({enabled:enabled.value,sourceType:sourceType.value,headerName:headerName.value,
  allow:allow.value,deny:deny.value,status:status.value,message:message.value}))}
</script>
<template>
 <button @click="open">配置 IP 访问限制</button>
 <Modal v-if="show" title="IP 访问限制" @close="close">
  <p class="notice">仅对当前接口生效。启用时填写允许名单或拒绝名单中的一项，IP 地址及网段每行一条。存在全局或组合规则时，请使用高级策略配置。</p>
  <p v-if="loading">正在读取当前规则…</p>
  <form v-else-if="view" @submit.prevent="submit">
   <NativePolicyLocation :resource="view.nativeResource"/>
   <fieldset :disabled="saving||saved||!view.editable">
   <label class="check"><input v-model="enabled" type="checkbox">启用 IP 访问限制</label>
   <label class="field">客户端 IP 来源<select v-model="sourceType"><option value="default">默认：连接对端 IP</option><option value="origin-source">连接对端 IP</option><option value="header">从请求头读取</option></select></label>
   <template v-if="sourceType==='header'"><p class="notice warn">只有可信代理会覆盖该请求头时才使用此选项，否则调用方可能伪造来源 IP。</p><label class="field">来源请求头<input v-model="headerName" placeholder="留空使用 X-Forwarded-For"></label></template>
   <label class="field">允许的地址或网段（每行一条）<textarea v-model="allow" rows="4" placeholder="例如 192.168.1.0/24"/></label>
   <label class="field">拒绝的地址或网段（每行一条）<textarea v-model="deny" rows="4" placeholder="例如 192.0.2.10"/></label>
   <label class="field">拒绝时返回的状态码<input v-model="status" type="number" min="100" max="599" placeholder="留空使用默认值 403"></label>
   <label class="field">拒绝时返回的信息<textarea v-model="message" rows="2" placeholder="留空使用默认信息"/></label>
   <button class="primary">{{saving?'正在保存…':'保存规则'}}</button>
  </fieldset></form>
  <p v-if="saved" class="notice" role="status">{{ saving?'规则已保存，正在回读网关配置…':view?'已保存并回读网关配置。':'规则已保存。' }} <button @click="open" :disabled="saving">读取最新规则</button></p>
  <p v-if="error" class="error" role="alert">{{error}}</p>
 </Modal>
</template>
<style scoped>fieldset{border:0;padding:0;min-width:0}</style>
