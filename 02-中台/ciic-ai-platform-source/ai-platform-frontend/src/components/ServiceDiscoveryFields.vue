<script setup lang="ts">
import {computed,onMounted,ref} from 'vue';import {api} from '../api';
import AddressRows from './AddressRows.vue';
import {configurationField as get,setConfigurationField,lineValues} from './configurationFields';
const model=defineModel<any>({required:true});defineProps<{editing?:boolean,proxyLocked?:boolean,singleHttp?:boolean}>();
const types=[['dns','DNS 域名'],['static','固定地址']];
const type=computed(()=>get(model.value,'type','dns'));
const protocol = computed(() => String(get(model.value, 'protocol', '')).toLowerCase());
const defaultPort = computed(() => dnsProtocolPort(protocol.value));
const port = computed<number | string>(() => get(model.value, 'port', defaultPort.value ?? 443));
let suggestedDnsPort = defaultPort.value;
let previousDnsPort: { value: number | string; automatic: boolean } | undefined;
const proxySupported=computed(()=>type.value==='dns'&&String(get(model.value,'protocol','')).toLowerCase()==='https'&&Number(get(model.value,'port',0))===443&&lineValues(String(get(model.value,'domain',''))).length===1);
function set(path:string,value:any){model.value=setConfigurationField(model.value,path,value)}
function value(e:Event){return (e.target as HTMLInputElement).value}
function dnsProtocolPort(scheme: string) {
  if (scheme === 'http') return 80;
  if (scheme === 'https') return 443;
}
function usesSuggestedPort() {
  return get(model.value, 'port', '') === '' ||
    (suggestedDnsPort !== undefined && Number(port.value) === suggestedDnsPort);
}
function changeType(e: Event) {
  if (type.value === 'dns') {
    previousDnsPort = { value: port.value, automatic: usesSuggestedPort() };
  }
  const nextType = value(e);
  const next = { ...model.value, type: nextType };
  if (nextType === 'static') next.port = 80;
  if (nextType === 'dns') {
    if (previousDnsPort && !previousDnsPort.automatic) {
      next.port = previousDnsPort.value;
      suggestedDnsPort = undefined;
    } else {
      next.port = defaultPort.value ?? (Number(previousDnsPort?.value) || 443);
      suggestedDnsPort = next.port;
    }
  }
  model.value = next;
}
function changeProtocol(e: Event) {
  const nextProtocol = value(e);
  const next = { ...model.value, protocol: nextProtocol };
  if (type.value === 'dns') {
    const nextPort = dnsProtocolPort(nextProtocol);
    if (!usesSuggestedPort()) suggestedDnsPort = undefined;
    else if (nextPort !== undefined) {
      next.port = nextPort;
      suggestedDnsPort = nextPort;
    }
  }
  model.value = next;
}
function editPort(e: Event) {
  if (type.value === 'dns') suggestedDnsPort = undefined;
  const input = value(e);
  set('port', input === '' ? '' : Number(input));
}
function restoreDefaultPort() {
  suggestedDnsPort = defaultPort.value;
  if (suggestedDnsPort !== undefined) set('port', suggestedDnsPort);
}
const proxyNames=ref<string[]>([]),proxyStatus=ref<'loading'|'ready'|'error'>('loading');
async function loadProxies(){proxyStatus.value='loading';try{const names=await api<unknown>('/platform/gateway/service-source-proxies');if(!Array.isArray(names)||names.some(name=>typeof name!=='string'))throw Error();proxyNames.value=names;proxyStatus.value='ready'}catch{proxyStatus.value='error'}}
onMounted(loadProxies);
</script>
<template><div class="discovery-fields"><label class="field">服务发现方式<select aria-label="服务发现方式" :value="type" :disabled="editing" @change="changeType"><option v-for="[key,label] in types" :key="key" :value="key">{{label}}</option><option v-if="!types.some(t=>t[0]===type)" :value="type">{{type}}</option></select></label>
  <label v-if="singleHttp" class="field">{{type==='dns'?'域名':'固定地址'}}<input required :placeholder="type==='dns'?'example.com':'10.0.0.8:8080'" :value="get(model,'domain')" @input="set('domain',value($event).trim())"></label>
  <AddressRows v-else :key="type" :label="type==='dns'?'域名':'固定地址'"
    :placeholder="type==='dns'?'example.com':'10.0.0.8:8080'" required
    :model-value="lineValues(String(get(model,'domain')))" @update:model-value="set('domain',$event.join(','))"/>
  <div class="grid two">
    <div v-if="type!=='static'">
      <label class="field">服务端口
        <input :value="port" type="number" required min="1" max="65535" @input="editPort">
      </label>
      <button v-if="type==='dns' && defaultPort!==undefined && Number(port)!==defaultPort"
        type="button" class="port-default" @click="restoreDefaultPort">使用默认端口 {{defaultPort}}</button>
    </div>
    <label class="field">连接协议
      <select aria-label="连接协议" :value="protocol" @change="changeProtocol">
        <option value="">自动识别</option>
        <option value="http">HTTP</option>
        <option value="https">HTTPS</option>
        <option v-if="!singleHttp" value="grpc">gRPC</option>
        <option v-if="!singleHttp" value="grpcs">gRPC TLS</option>
      </select>
    </label>
  </div>
  <label v-if="['https','grpcs'].includes(get(model,'protocol'))" class="field">TLS 服务名称（SNI）<input :value="get(model,'sni')" placeholder="留空使用目标域名" @input="set('sni',value($event))"></label><label v-if="proxySupported||get(model,'proxyName')" class="field">出站代理<select :value="get(model,'proxyName')" :disabled="proxyLocked||(proxySupported&&proxyStatus!=='ready')" @change="set('proxyName',value($event)||null)"><option value="">不使用代理</option><option v-if="get(model,'proxyName')&&(!proxySupported||!proxyNames.includes(get(model,'proxyName')))" :value="get(model,'proxyName')">{{get(model,'proxyName')}}{{proxySupported?'（未在当前列表中找到）':'（当前连接方式不支持）'}}</option><template v-if="proxySupported"><option v-for="name in proxyNames" :key="name" :value="name">{{name}}</option></template></select><small v-if="proxyLocked">该服务的代理由模型提供者维护，暂不支持在此修改。</small><small v-else-if="!proxySupported">出站代理仅支持单地址的 DNS 域名来源和 HTTPS 443 端口；当前配置不受支持，可选择不使用代理。</small><small v-else-if="proxyStatus==='loading'">正在读取可用代理…</small><small v-else-if="proxyStatus==='error'">暂时无法读取代理，当前配置保持不变。<button type="button" @click="loadProxies">重新读取</button></small><small v-else>代理服务器由平台管理员维护；此处支持单域名 HTTPS 443 服务。</small></label></div></template>
<style scoped>
details{margin:16px 0}
summary{cursor:pointer;font-weight:600}
.port-default{margin-top:-8px;margin-bottom:12px;min-height:32px;color:var(--primary)}
</style>
