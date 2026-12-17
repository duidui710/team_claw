<script setup lang="ts">
import {computed,ref,onMounted,watch} from 'vue';import {api,errorMessage} from '../api';import PolicyEditor from './PolicyEditor.vue';import UpstreamSelect from './UpstreamSelect.vue';import NativePluginFields from './NativePluginFields.vue';
import {nativeAccessKind} from '../nativeAccessRules';
import SharedRuleTargets from './SharedRuleTargets.vue';
const props=defineProps<{modelValue:any,mode?:string,pluginName?:string,policyField?:string,protocol?:string,routes?:any[],scopedAuthorization?:boolean,strictScope?:boolean}>(),emit=defineEmits<{'update:modelValue':[value:any]}>();
const consumers=ref<any[]>([]),selectedRoute=ref(''),error=ref(''),applicationNames=ref<Record<string,string>>({}),authorizationDirty=ref(false);
const cfg=computed(()=>props.modelValue),field=computed(()=>props.policyField||''),policy=computed(()=>cfg.value.settings?.policy);
const access=computed(()=>cfg.value.settings?.accessRules?.[selectedRoute.value]||cfg.value.settings?.accessPolicy);
const editable=computed(()=>({[field.value]:policy.value}));
const selectedRule=ref(''),ruleDirty=ref(false);
const rules=computed(()=>cfg.value.settings?.scopedRules||{});
const rule=computed(()=>rules.value[selectedRule.value]);
const ruleEnabled=computed(()=>props.strictScope?rule.value?.state==='ACTIVE':rule.value?.enabled===true);
const ruleForm=ref<{validate:()=>void}>();
function validate(){
  if(props.strictScope&&rule.value&&!Object.values(rule.value.conditions).some(values=>Array.isArray(values)&&values.length))
    throw new Error('请至少选择一个生效目标。');
  ruleForm.value?.validate();
}
defineExpose({validate});
watch(rules,value=>{if(!value[selectedRule.value])selectedRule.value=Object.keys(value)[0]||''},{immediate:true});
const accessKind=computed(()=>nativeAccessKind(props.pluginName||''));
function configuredOnlyTarget(conditions:any){
  if(props.strictScope||!conditions.domain?.length)return '';
  if(conditions.ingress?.length&&(accessKind.value==='request-block'||accessKind.value==='ip-restriction'))return 'domain';
  if(accessKind.value==='request-block'&&conditions.service?.length)return 'service';
  return '';
}
const rangeEffect=computed(()=>{
  if(!rule.value)return '';
  if(props.strictScope)return '所选类别同时匹配，同类任一目标即可。';
  const conditions=rule.value.conditions;
  const storedOnly=configuredOnlyTarget(conditions);
  if(storedOnly==='domain'){
    const family=accessKind.value==='request-block'?'请求屏蔽':'IP 限制';
    const scope=conditions.service?.length?'接口和上游服务同时匹配':'接口匹配';
    return '这条'+family+'按'+scope+'。经其他域名访问时，仍会应用该规则。';
  }
  if(storedOnly==='service')return '这条请求屏蔽按域名匹配。此域名下指向其他上游服务的请求也在范围内。';
  return '';
});
function rangeConditions(value:any){
  const conditions=value.conditions;
  const storedOnly=configuredOnlyTarget(conditions);
  return [['ingress','接口'],['domain','域名'],['service','上游服务']]
    .filter(([key])=>conditions[key]?.length)
    .map(([key,label])=>({label:label+(key===storedOnly?'（登记值）':''),values:conditions[key].map((name:string)=>key==='ingress'?routeLabel(name):name).join('、')}));
}
function ruleLabel(value:any){
  return value.title || rangeConditions(value).map(condition=>condition.label+' '+condition.values).join(' / ');
}
function changeRule(changes:any){ruleDirty.value=true;set('scopedRules',{...rules.value,[selectedRule.value]:{...rule.value,...changes}})}
function setRuleEnabled(event:Event){
  const enabled=(event.target as HTMLInputElement).checked;
  changeRule(props.strictScope?{state:enabled?'ACTIVE':'DISABLED'}:{enabled});
}
function ruleSetting(key:string,value:any){changeRule({settings:{...rule.value.settings,[key]:value}})}
function allowInRule(name:string,value:boolean){
  const allowed=new Set<string>(rule.value.settings.allow||[]);
  if(value)allowed.add(name);else allowed.delete(name);
  ruleSetting('allow',[...allowed]);
}
function businessConsumer(value:any){return !value.consumerName.startsWith('platform-probe-')&&!value.consumerName.startsWith('platform-trial-')}
function set(key:string,value:any){emit('update:modelValue',{...cfg.value,settings:{...cfg.value.settings,[key]:value}})}
function setRuntime(key:string,value:any){set('runtime',{...cfg.value.settings.runtime,[key]:value})}
const collector=computed(()=>String(cfg.value.settings?.runtime?.collector_cluster||'').split('|'));
function setCollector(service:string,port:string){setRuntime('collector_cluster',`outbound|${port}||${service}`)}
function changePolicy(value:any){emit('update:modelValue',{...cfg.value,enabled:!!value[field.value],settings:{...cfg.value.settings,policy:value[field.value]??null,...(field.value==='staticResponse'&&value[field.value]&&cfg.value.settings.probeExpectedStatus!==undefined?{probeExpectedStatus:value[field.value].status}:{})}})}
function pool(key:string,value:any){set('policy',{...policy.value,[key]:value})}
function addDeployment(){const rows=policy.value.deployments;let n=rows.length+1;while(rows.some((x:any)=>x.deploymentId==='deployment-'+n))n++;pool('deployments',[...rows,{deploymentId:'deployment-'+n,upstreamId:rows[0]?.upstreamId||'',upstreamPath:rows[0]?.upstreamPath||'/v1/chat/completions',upstreamModel:'',weight:1}])}
function balanceWeights(){const rows=policy.value.deployments,base=Math.floor(100/rows.length),extra=100%rows.length;pool('deployments',rows.map((x:any,i:number)=>({...x,weight:base+(i<extra?1:0)})))}
function deployment(index:number,key:string,value:any){const rows=policy.value.deployments.map((x:any,i:number)=>i===index?{...x,[key]:value}:x);pool('deployments',rows)}
function routeLabel(name:string){const route=props.routes?.find(x=>x.name===name);return route?.paths?.map((x:any)=>x.path).join(' · ')||name}
function authorize(name:string,allowed:boolean){authorizationDirty.value=true;const auth=access.value;const list=new Set<string>(auth.allowedConsumers||[]);allowed?list.add(name):list.delete(name);const next={...auth,enabled:true,allowedConsumers:[...list],allowedCredentialTypes:['key-auth']};if(cfg.value.settings.accessRules)set('accessRules',{...cfg.value.settings.accessRules,[selectedRoute.value]:next});else set('accessPolicy',next)}
onMounted(async()=>{selectedRoute.value=Object.keys(cfg.value.settings?.accessRules||{})[0]||'';try{if(props.mode==='AUTHORIZATION'||props.scopedAuthorization){consumers.value=(await api<any>('/platform/gateway/consumers')).items;await Promise.allSettled(consumers.value.filter(x=>/^platform-[a-z0-9]{32}$/.test(x.consumerName)).map(async x=>{const app=await api<any>('/applications/app-'+x.consumerName.slice(9));applicationNames.value[x.consumerName]=app.name}));}}catch(e){error.value=errorMessage(e)}});
</script>
<template><section class="plugin-business-editor">
<template v-if="mode==='SCOPED_RULES'&&rule">
  <h3>{{scopedAuthorization?'访问授权':'治理规则'}}</h3>
  <label class="field">{{strictScope?'选择规则':'生效范围'}}<select v-model="selectedRule" :disabled="ruleDirty" :aria-label="strictScope?'选择规则':'生效范围'">
    <option v-for="(entry,id) in rules" :key="id" :value="id">{{ruleLabel(entry)}}</option>
  </select></label>
  <dl class="rule-range">
    <div v-for="condition in rangeConditions(rule)" :key="condition.label">
      <dt>{{condition.label}}</dt><dd>{{condition.values}}</dd>
    </div>
  </dl>
  <p v-if="rangeEffect" class="notice" role="note">{{rangeEffect}}</p>
  <details v-if="strictScope" :key="selectedRule" class="expert-editor">
    <summary>修改名称和生效条件</summary>
    <label class="field">规则名称<input :value="rule.title" required maxlength="80"
      @input="changeRule({title:($event.target as HTMLInputElement).value})"></label>
    <SharedRuleTargets :model-value="rule.conditions" :routes="routes||[]" @update:model-value="changeRule({conditions:$event})" />
  </details>
  <p v-if="ruleDirty" class="small muted">保存后读取最新配置，再切换范围。</p>
  <template v-if="scopedAuthorization">
    <p class="small muted">{{rule.enabled?'此范围的鉴权已生效。':'此范围的鉴权当前停用。'}} 选择允许访问的消费者。</p>
    <label v-for="consumer in consumers.filter(businessConsumer)" :key="consumer.consumerName" class="toggle">
      <input type="checkbox" :checked="rule.settings.allow?.includes(consumer.consumerName)" @change="allowInRule(consumer.consumerName,($event.target as HTMLInputElement).checked)">
      {{applicationNames[consumer.consumerName]||consumer.consumerName}}
    </label>
  </template>
  <template v-else>
    <label class="toggle"><input type="checkbox" :checked="ruleEnabled" @change="setRuleEnabled">在此范围启用</label>
    <NativePluginFields :key="selectedRule" ref="ruleForm" :name="pluginName||''" :enabled="ruleEnabled" :model-value="rule.settings"
      @update:model-value="changeRule({settings:$event})" />
  </template>
</template>
<template v-else-if="mode==='CAPTURE_RUNTIME'&&cfg.settings?.runtime">
  <h3>采集投递</h3>
  <p class="small muted">保存后应用到使用此采集设置的接口。</p>
  <div class="grid two">
    <label class="field">采集服务名称<input :value="collector[3]||''" required maxlength="253" pattern="[A-Za-z0-9_.\-]+" @input="setCollector(($event.target as HTMLInputElement).value,collector[1]||'')"></label>
    <label class="field">采集服务端口<input type="number" :value="collector[1]||''" required min="1" max="65535" @input="setCollector(collector[3]||'',($event.target as HTMLInputElement).value)"></label>
  </div>
  <label class="field">投递请求的主机名<input :value="cfg.settings.runtime.collector_authority" required maxlength="253" @input="setRuntime('collector_authority',($event.target as HTMLInputElement).value)"><small>目标服务要求的 Host，可包含端口。</small></label>
  <template v-if="'request_context' in cfg.settings.runtime || 'mcp_session_link' in cfg.settings.runtime">
    <h3>记录关联</h3>
    <label v-if="'request_context' in cfg.settings.runtime" class="toggle"><input type="checkbox" role="switch" :checked="cfg.settings.runtime.request_context" @change="setRuntime('request_context',($event.target as HTMLInputElement).checked)">关联同一次请求</label>
    <label v-if="'mcp_session_link' in cfg.settings.runtime" class="toggle"><input type="checkbox" role="switch" :checked="cfg.settings.runtime.mcp_session_link" @change="setRuntime('mcp_session_link',($event.target as HTMLInputElement).checked)">关联同一个 MCP 会话</label>
  </template>
</template>
<template v-else-if="mode==='AUTHORIZATION'&&(cfg.settings?.accessRules||cfg.settings?.accessPolicy)"><h3>应用访问授权</h3><label v-if="cfg.settings.accessRules" class="field">生效接口<select v-model="selectedRoute" :disabled="authorizationDirty"><option v-for="route in Object.keys(cfg.settings.accessRules)" :key="route" :value="route">{{routeLabel(route)}}</option></select></label><p class="small muted">作用于所选接口。每次保存一个接口，修改后先保存再切换其他接口。更改会同步应用授权并发布，不修改现有Key。</p><label v-for="consumer in consumers.filter(x=>x.consumerName.startsWith('platform-')&&!x.consumerName.startsWith('platform-probe-')&&!x.consumerName.startsWith('platform-trial-'))" :key="consumer.consumerName" class="toggle"><input type="checkbox" :checked="access.allowedConsumers?.includes(consumer.consumerName)" @change="authorize(consumer.consumerName,($event.target as HTMLInputElement).checked)">{{applicationNames[consumer.consumerName]||consumer.consumerName}}</label></template>
<template v-else-if="field==='aiRouting'&&policy"><h3>模型部署池</h3><label class="field">主部署<select aria-label="主部署" :value="policy.primaryDeploymentId||''" :disabled="!!policy.loadBalancing" @change="pool('primaryDeploymentId',($event.target as HTMLSelectElement).value||null)"><option value="">按权重分配</option><option v-for="d in policy.deployments" :key="d.deploymentId" :value="d.deploymentId">{{d.deploymentId}} · {{d.upstreamModel}}</option></select><small>主部署故障后，后续请求可切换到备用部署。</small></label><label class="field">对外模型名称<input :value="policy.logicalModel" @input="pool('logicalModel',($event.target as HTMLInputElement).value)"></label><fieldset v-for="(d,i) in policy.deployments" :key="i"><legend>部署 {{Number(i)+1}}</legend><label class="field">部署标识<input :value="d.deploymentId" maxlength="32" @input="deployment(Number(i),'deploymentId',($event.target as HTMLInputElement).value)"></label><UpstreamSelect :model-value="d.upstreamId" label="上游服务" @update:model-value="deployment(Number(i),'upstreamId',$event)"/><label class="field">上游接口路径<input :value="d.upstreamPath" @input="deployment(Number(i),'upstreamPath',($event.target as HTMLInputElement).value)"></label><label class="field">实际模型名称<input :value="d.upstreamModel" @input="deployment(Number(i),'upstreamModel',($event.target as HTMLInputElement).value)"></label><label class="field">权重<input type="number" min="1" max="100" :value="d.weight" @input="deployment(Number(i),'weight',Number(($event.target as HTMLInputElement).value))"></label><button type="button" :disabled="policy.deployments.length===1" @click="set('policy',{...policy,primaryDeploymentId:policy.primaryDeploymentId===d.deploymentId?null:policy.primaryDeploymentId,deployments:policy.deployments.filter((_:any,n:number)=>n!==Number(i))})">移除此部署</button></fieldset><p class="small muted">最多16个部署，权重合计须为100。当前合计：{{policy.deployments.reduce((sum:number,d:any)=>sum+Number(d.weight||0),0)}}</p><div class="actions"><button type="button" :disabled="policy.deployments.length>=16" @click="addDeployment">添加模型部署</button><button type="button" @click="balanceWeights">平均分配权重</button></div></template>
<template v-else-if="mode==='BUSINESS_POLICY'&&!field.startsWith('aiRouting.')"><PolicyEditor :model-value="editable" :protocol="protocol||'HTTP'" :only-keys="[field]" :enabled-override="cfg.enabled" @update:model-value="changePolicy"/></template>
<template v-else-if="field==='aiRouting.sessionAffinity'"><label class="toggle"><input type="checkbox" :checked="cfg.enabled&&policy?.enabled" @change="emit('update:modelValue',{...cfg,enabled:($event.target as HTMLInputElement).checked,settings:{...cfg.settings,policy:{enabled:true}}})">会话粘连到同一模型部署</label><p class="small muted">作用于当前模型接口，优先复用对应部署的KV缓存。</p></template><template v-else-if="field==='aiRouting.loadBalancing'"><label class="toggle"><input type="checkbox" :checked="cfg.enabled" @change="emit('update:modelValue',{...cfg,enabled:($event.target as HTMLInputElement).checked})">智能负载均衡</label><label class="field">调度方式<select :value="policy?.strategy||'LEAST_BUSY'" @change="set('policy',{strategy:($event.target as HTMLSelectElement).value})"><option value="LEAST_BUSY">空闲优先</option></select></label></template>
<label v-if="field==='staticResponse'&&cfg.settings.probeExpectedStatus!==undefined" class="field">发布预检期望状态<input type="number" min="200" max="299" :value="cfg.settings.probeExpectedStatus" @input="set('probeExpectedStatus',Number(($event.target as HTMLInputElement).value))"><small>开启静态应答时与应答状态一致；关闭后填写真实上游的成功状态。</small></label>
<p v-if="error" role="alert" class="error">{{error}}</p>
</section></template>
<style scoped>
.rule-range{margin:8px 0 16px;padding:8px 12px;border-left:2px solid var(--line);font-size:13px}.rule-range div{display:flex;flex-wrap:wrap;gap:8px;padding:3px 0}.rule-range dt{font-weight:600}.rule-range dd{margin:0;overflow-wrap:anywhere}
.plugin-business-editor{margin:20px 0}.toggle{display:flex;align-items:center;gap:10px;margin:16px 0}.toggle input{width:18px;height:18px}fieldset{border:1px solid #e5ecef;border-radius:10px;padding:16px;margin:14px 0}legend{font-size:13px;color:#586f7c}</style>
