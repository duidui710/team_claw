<script setup lang="ts">
import { upstreamAuthLabel } from '../upstream-auth-copy';
import {computed,onUnmounted,ref,useId,watch} from 'vue';
import {api,errorMessage,type Page} from '../api';
import {mergePageItems,pageParameters} from '../paged-options';
import type { SelectedUpstream } from '../interface-specifications';
const props=withDefaults(defineProps<{modelValue?:string;label?:string;disabled?:boolean;required?:boolean;requireFixedCredential?:boolean;forTrial?:boolean;forRestMcpMember?:boolean;serviceKind?:'model'|'http'}>(),{modelValue:'',label:'服务资源'});
const emit=defineEmits<{'update:modelValue':[value:string];resolved:[upstream:SelectedUpstream|undefined]}>();
type UpstreamOption = SelectedUpstream & {
  name: string;
  host?: string;
  port?: number;
  authMode?: string;
  archived?: boolean | number;
  hasCredential?: boolean | number;
  discoveredService?: boolean | number;
  sourceMissing?: boolean;
  associationState?: string;
};
const missingNotice=useId();
const search=ref(''),appliedSearch=ref(''),rows=ref<UpstreamOption[]>([]),selected=ref<UpstreamOption>();
const hasMore=ref(false),cursor=ref<string|null>(null),busy=ref(false),error=ref('');
let controller:AbortController|undefined,selectedController:AbortController|undefined,sequence=0;
const missingSource=computed(()=>selected.value?.upstreamId===props.modelValue&&selected.value?.sourceMissing===true);
const associationIssues:Record<string,string>={
 MISSING:'在当前网关找不到原生服务来源',
 CHANGED:'原生服务来源已变更，尚未重新确认关联',
 RECREATED:'原生服务来源所在资源已重建，尚未重新确认关联',
 TARGET_CHANGED:'关联指向的网关已变化，尚未重新确认',
 UNVERIFIED:'此前的来源关联尚未核对',
};
const associationIssue=computed(()=>associationIssues[selected.value?.associationState||'']||'无法确认当前网关中的服务来源');
const selection=computed({get:()=>missingSource.value?'':props.modelValue,set:value=>emit('update:modelValue',value)});
const options=computed(()=>selected.value&&!missingSource.value&&!rows.value.some(u=>u.upstreamId===selected.value?.upstreamId)
  ?[selected.value,...rows.value]:rows.value);
const groupedOptions=computed(()=>props.serviceKind?[
 {label:'Higress AI 服务提供者',items:options.value.filter(u=>u.aiProvider&&(props.serviceKind==='model'||u.upstreamId===props.modelValue))},
 {label:props.serviceKind==='model'?'普通 HTTP 服务（不创建 AI 路由）':'普通 HTTP 服务',items:options.value.filter(u=>!u.aiProvider)},
].filter(group=>group.items.length):[{label:'',items:options.value}]);
function incompatibility(service:UpstreamOption){
 if(props.serviceKind==='http'&&service.aiProvider)return '请选择普通 HTTP 服务';
 if(service.archived)return '已归档';
 if(props.forRestMcpMember&&service.authMode==='PASS_THROUGH')return '工具上游不支持透传应用 Key';
 if(props.forRestMcpMember&&service.aiProvider)return '请选择 HTTP 服务';
 if(props.forTrial&&service.authMode==='PASS_THROUGH'&&!service.hasCredential)return '试用需要上游签发的试用 Key';
 if(!props.requireFixedCredential)return '';
 if(!props.forTrial&&service.discoveredService)return '模型部署池需用固定地址';
 return service.authMode==='FIXED_UPSTREAM_CREDENTIAL'?'':'需独立 Bearer 凭据';
}
function optionLabel(u:UpstreamOption){
 const issue=incompatibility(u);
 return u.name+(u.host?' · '+u.host+(u.port?':'+u.port:''):'')
  +(u.authMode?' · '+upstreamAuthLabel(u.authMode):'')
  +(u.authMode==='PASS_THROUGH'&&u.hasCredential!=null?(u.hasCredential?' · 已配置上游签发的试用 Key':' · 未配置上游签发的试用 Key'):'')
  +(issue?'（'+issue+'）':'');
}
async function load(more=false){
 const seq=++sequence;controller?.abort();controller=new AbortController();busy.value=true;error.value='';
 if(!more){appliedSearch.value=search.value.trim();cursor.value=null;hasMore.value=false;rows.value=[]}
 try {
  const page=await api<Page<UpstreamOption>>('/upstreams/options?'+pageParameters(appliedSearch.value,more?cursor.value:null),{signal:controller.signal});
  if(seq!==sequence)return;
  rows.value=mergePageItems(more?rows.value:[],page.items,u=>u.upstreamId);
  cursor.value=page.nextCursor;
  hasMore.value=page.hasMore;
  if(!more)await resolveSelection(props.modelValue);
 }
 catch(e){if(seq===sequence&&!(e instanceof DOMException&&e.name==='AbortError'))error.value=errorMessage(e)}
 finally{if(seq===sequence)busy.value=false}
}
async function resolveSelection(value: string){
 selectedController?.abort();
 if(!value){selected.value=undefined;return}
 const known=rows.value.find(u=>u.upstreamId===value);if(known){selected.value=known;return}
 selectedController=new AbortController();const signal=selectedController.signal;
 try{const row=await api<UpstreamOption>('/upstreams/options/'+encodeURIComponent(value),{signal});if(!signal.aborted&&props.modelValue===value)selected.value=row}
 catch(e){if(!signal.aborted){selected.value=undefined;error.value=errorMessage(e)}}
}
watch(()=>props.modelValue,value=>{selected.value=undefined;void resolveSelection(value)});
watch(selected,value=>emit('resolved',value?.sourceMissing?undefined:value),{immediate:true});
onUnmounted(()=>{controller?.abort();selectedController?.abort();sequence++});
load();
</script>
<template>
  <div class="upstream-select">
    <label class="field">
      {{ label }}
      <select v-model="selection" :aria-label="label" :disabled="disabled" :required="required"
              :aria-describedby="missingSource ? missingNotice : undefined">
        <option value="" disabled>选择服务资源</option>
        <template v-for="group in groupedOptions" :key="group.label">
        <optgroup v-if="group.label" :label="group.label">
        <option v-for="u in group.items" :key="u.upstreamId" :value="u.upstreamId" :disabled="!!incompatibility(u)">
          {{optionLabel(u)}}
        </option>
        </optgroup>
        <template v-else>
        <option v-for="u in group.items" :key="u.upstreamId" :value="u.upstreamId" :disabled="!!incompatibility(u)">
          {{optionLabel(u)}}
        </option>
        </template>
        </template>
      </select>
    </label>
    <p v-if="missingSource" :id="missingNotice" class="small error" role="status">
      「{{ selected?.name }}」：{{ associationIssue }}。{{ disabled ? '' : '请到上游服务管理核对，或选择其他可用服务。' }}
    </p>
    <p v-if="requireFixedCredential" class="small muted">{{forTrial?'模型映射试用需要独立 Bearer 凭据。':'模型部署池使用固定地址或域名，并配置独立 Bearer 凭据。'}}</p>
    <div class="selector-search">
      <input v-model="search" :aria-label="'搜索'+label" :disabled="disabled" maxlength="100" placeholder="按服务名称搜索" @keydown.enter.prevent="load()">
      <button type="button" :disabled="disabled||busy" @click="load()">搜索</button>
      <button v-if="hasMore" type="button" :disabled="disabled||busy" @click="load(true)">加载更多</button>
    </div>
    <p v-if="busy" class="small muted" role="status">正在读取服务…</p>
    <p v-else-if="!rows.length&&!error" class="small muted">没有符合条件的服务，可更换关键词。</p>
    <p v-if="error" class="error" role="alert">{{error}} <button type="button" :disabled="disabled||busy" @click="load()">重新加载</button></p>
  </div>
</template>
<style scoped>.upstream-select{min-width:0}.upstream-select .field{margin-bottom:8px}.selector-search{display:flex;gap:8px;align-items:center;margin-bottom:16px}.selector-search input{min-width:0;flex:1}.selector-search button{white-space:nowrap}.upstream-select .error{font-size:13px}@media(max-width:560px){.selector-search{flex-wrap:wrap}.selector-search input{flex-basis:100%}}</style>
