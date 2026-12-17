<script setup lang="ts">
import {computed,onUnmounted,ref,watch} from 'vue';
import {api,errorMessage,type Page} from '../api';
import {mergePageItems,pageParameters} from '../paged-options';

const props=withDefaults(defineProps<{modelValue?:string}>(),{modelValue:''});
const emit=defineEmits<{'update:modelValue':[value:string]}>();
const search=ref(''),appliedSearch=ref(''),rows=ref<any[]>([]),selected=ref<any>();
const cursor=ref<string|null>(null),hasMore=ref(false),busy=ref(false),error=ref('');
let controller:AbortController|undefined,selectedController:AbortController|undefined,sequence=0;
const options=computed(()=>selected.value&&!rows.value.some(c=>c.capabilityId===selected.value.capabilityId)?[selected.value,...rows.value]:rows.value);
async function load(more=false){
 const seq=++sequence;controller?.abort();controller=new AbortController();busy.value=true;error.value='';
 if(!more){appliedSearch.value=search.value.trim();cursor.value=null;hasMore.value=false;rows.value=[]}
 try{
  const page=await api<Page>('/market/capabilities/page?'+pageParameters(appliedSearch.value,more?cursor.value:null),{signal:controller.signal});
  if(seq!==sequence)return;
  rows.value=mergePageItems(more?rows.value:[],page.items,c=>c.capabilityId);cursor.value=page.nextCursor;hasMore.value=page.hasMore;
 }catch(e){if(seq===sequence&&!(e instanceof DOMException&&e.name==='AbortError'))error.value=errorMessage(e)}
 finally{if(seq===sequence)busy.value=false}
}
watch(()=>props.modelValue,async value=>{
 selectedController?.abort();selected.value=undefined;if(!value)return;
 const known=rows.value.find(c=>c.capabilityId===value);if(known){selected.value=known;return}
 selectedController=new AbortController();const signal=selectedController.signal;
 try{const row=await api('/market/capabilities/'+encodeURIComponent(value),{signal});if(!signal.aborted&&props.modelValue===value)selected.value=row}
 catch{if(!signal.aborted&&props.modelValue===value)selected.value={capabilityId:value,name:'当前能力（信息暂不可用）'}}
},{immediate:true});
onUnmounted(()=>{controller?.abort();selectedController?.abort();sequence++});
load();
</script>

<template>
 <div class="capability-filter">
  <select aria-label="能力筛选" :value="modelValue" @change="emit('update:modelValue',($event.target as HTMLSelectElement).value)">
   <option value="">全部能力</option>
   <option v-for="c in options" :key="c.capabilityId" :value="c.capabilityId">{{c.name}}</option>
  </select>
  <details>
   <summary>查找更多能力</summary>
   <div class="capability-search">
    <input v-model="search" aria-label="搜索能力筛选" maxlength="100" placeholder="按能力名称搜索" @keydown.enter.prevent="load()">
    <button type="button" :disabled="busy" @click="load()">搜索</button>
    <button v-if="hasMore" type="button" :disabled="busy" @click="load(true)">加载更多</button>
   </div>
   <p v-if="busy" class="small muted" role="status">正在读取能力…</p>
   <p v-else-if="!rows.length&&!error" class="small muted">没有符合条件的能力，可更换关键词。</p>
  </details>
  <p v-if="error" class="error" role="alert">能力列表暂不可用，记录仍可查看。 <button type="button" :disabled="busy" @click="load()">重试</button></p>
 </div>
</template>

<style scoped>
.capability-filter{min-width:150px}.capability-filter select{width:100%}.capability-filter details{font-size:12px;color:#62798a}.capability-filter summary{cursor:pointer}.capability-search{display:flex;gap:6px;flex-wrap:wrap;margin-top:5px}.capability-search input{min-width:130px;flex:1}.capability-search button{white-space:nowrap}.capability-filter p{margin:4px 0 0}
</style>
