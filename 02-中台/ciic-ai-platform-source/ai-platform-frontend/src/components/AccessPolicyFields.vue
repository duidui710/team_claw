<script setup lang="ts">
import {computed,onMounted,ref} from 'vue';import {api,errorMessage} from '../api';import {consumerLabel,consumerMatches} from './consumerLabels';
const props=defineProps<{modelValue:any,managed?:boolean}>(),emit=defineEmits<{'update:modelValue':[value:any]}>();
const rows=ref<any[]>([]),search=ref(''),error=ref('');
const selected=computed<string[]>(()=>Array.isArray(props.modelValue?.allowedConsumers)?props.modelValue.allowedConsumers:[]);
const enabled=computed(()=>Boolean(props.modelValue?.enabled));
onMounted(async()=>{try{rows.value=(await api<{items:any[]}>('/platform/gateway/consumers')).items.filter(x=>x.nativeAvailable===true&&!x.consumerName.startsWith('platform-probe-')&&!x.consumerName.startsWith('platform-trial-'))}catch(e){error.value=errorMessage(e)}});
function update(value:any){emit('update:modelValue',{...(props.modelValue||{}),...value})}
function toggle(name:string,checked:boolean){const allowed=new Set(selected.value);checked?allowed.add(name):allowed.delete(name);update({allowedConsumers:[...allowed]})}
</script>
<template><section><h3>访问权限</h3><p v-if="managed" class="notice">此接口的应用授权通过申请与审核维护；当前配置随授权变更同步。</p><template v-else><label class="check"><input :checked="enabled" type="checkbox" @change="update({enabled:($event.target as HTMLInputElement).checked})">只允许已授权凭据调用</label><template v-if="enabled"><p class="small muted">在下方选择允许使用的应用或凭据；修改会立即影响调用。</p><label class="field">搜索应用或凭据名称<input v-model="search"></label><label v-for="row in rows.filter(x=>consumerMatches(x,search))" :key="row.consumerName" class="check"><input type="checkbox" :checked="selected.includes(row.consumerName)" @change="toggle(row.consumerName,($event.target as HTMLInputElement).checked)"> {{consumerLabel(row,rows)}}</label><p v-for="name in selected.filter(n=>!rows.some(x=>x.consumerName===n))" :key="name" class="small muted">已配置：{{name}}（当前列表未找到）</p><p v-if="error" class="error" role="alert">{{error}}；原有授权会保留。</p></template></template></section></template>
