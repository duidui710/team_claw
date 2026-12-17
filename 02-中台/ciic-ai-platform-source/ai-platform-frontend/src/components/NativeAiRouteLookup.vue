<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue';
import { api, nativeErrorMessage } from '../api';

type Identity={gateway:string;namespace:string;kind:string;name:string;uid:string;resourceVersion:string};
type Route={identity:Identity;paths:{host:string;path:string;pathType:string;kubernetesBackend:string}[]};
type Preview={name:string;declaration:Identity;primary:Route;fallback:Route|Record<string,never>;readOnly:true};
const name=ref(''), preview=ref<Preview>(), failure=ref(''), busy=ref(false);
let pending:AbortController|undefined;
function matchLabel(type:string){
  if(type==='Exact')return '精确匹配';
  if(type==='Prefix')return '前缀匹配';
  if(type==='ImplementationSpecific')return '按网关规则匹配';
  return type||'未声明匹配方式';
}
function reset(){pending?.abort();pending=undefined;preview.value=undefined;failure.value='';busy.value=false;}
watch(name,reset,{flush:'sync'});
onBeforeUnmount(reset);
async function load(){
  if(!name.value.trim()||busy.value)return;
  reset();
  const controller=new AbortController();pending=controller;busy.value=true;
  try{
    const data:Preview=await api('/platform/gateway/directory/routes/ai-preview?'+new URLSearchParams({name:name.value.trim()}),{signal:controller.signal});
    if(!controller.signal.aborted)preview.value=data;
  }catch(e){if(!controller.signal.aborted)failure.value=nativeErrorMessage(e);}
  finally{if(pending===controller){pending=undefined;busy.value=false;}}
}
</script>

<template>
  <details class="panel">
    <summary>按原生名称查看 AI 路由</summary>
    <p class="small muted">用原版 Higress 的「AI 路由」名称查找。只核对声明和转发路由，不编辑配置、不建立市场关联；网关须已授予该路由的读取权限。</p>
    <form class="toolbar" @submit.prevent="load">
      <label>原生 AI 路由名称 <input v-model="name" maxlength="54" autocomplete="off" required></label>
      <button type="submit" :disabled="busy||!name.trim()">{{busy?'正在读取…':'查看原生 AI 路由'}}</button>
    </form>
    <p v-if="failure" class="notice warn" role="alert">{{failure}}</p>
    <div v-if="preview" class="notice" aria-live="polite">
      <strong>{{preview.name}}</strong> <span class="small muted">网关：{{preview.declaration.gateway}}</span>
      <p>AI 路由声明：{{preview.declaration.name}}</p>
      <template v-for="[label,route] in ([['主转发路由',preview.primary],['故障回退路由',preview.fallback]] as const)" :key="label">
        <div v-if="route.identity">
          <p>{{label}}：{{route.identity.name}}</p>
          <ul v-if="route.paths.length"><li v-for="(path,index) in route.paths" :key="index">
            域名：{{path.host||'任意域名'}}；路径：{{path.path||'未声明'}}（{{matchLabel(path.pathType)}}）<span v-if="path.kubernetesBackend">；后端服务：{{path.kubernetesBackend}}</span>
          </li></ul>
          <p v-else class="small muted">未读取到该路由的域名和路径规则。</p>
        </div>
        <p v-else class="small muted">未配置故障回退。</p>
      </template>
      <p class="small muted">这里仅显示原生路由声明，不能据此判断实际流量走向。提供者凭据、鉴权和插件设置不在本次预览范围内。</p>
      <details>
        <summary>展开原生资源标识（排查用）</summary>
        <ul>
          <template v-for="[label,id] in ([['AI 路由声明',preview.declaration],['主转发路由',preview.primary.identity],['故障回退路由',preview.fallback.identity]] as const)" :key="label">
            <li v-if="id">{{label}}：{{id.kind}} / {{id.name}}；命名空间 {{id.namespace}}；UID {{id.uid}}；版本 {{id.resourceVersion}}</li>
          </template>
        </ul>
      </details>
    </div>
  </details>
</template>
