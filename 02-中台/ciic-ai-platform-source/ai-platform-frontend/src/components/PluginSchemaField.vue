<script setup lang="ts">
import { computed, ref } from 'vue';
import StructuredValue from './StructuredValue.vue';
import { customField,fieldTitle,fieldType,hasMask,initialField,matchesType,record,resolveSchema,variantMatches,withField,type FormSchema,type ValueType } from '../plugin-form';
const props=defineProps<{schema:FormSchema;root:FormSchema;modelValue?:unknown;label:string;required?:boolean;top?:boolean;fieldName?:string;validateActive?:boolean}>();
const emit=defineEmits<{'update:modelValue':[value:unknown]}>();
const resolved=computed(()=>resolveSchema(props.schema,props.root)), choice=ref<number>(), extraName=ref(''), extraError=ref('');
const variants=computed(()=> (resolved.value.oneOf || resolved.value.anyOf || []).map(v=>resolveSchema(v,props.root)));
const activeVariant=computed(()=>choice.value??variants.value.findIndex(v=>variantMatches(v,props.modelValue)));
const schema=computed(()=>{
 const variant=variants.value[activeVariant.value];
 if(!variant)return resolved.value;
 const merged: FormSchema={...resolved.value,...variant};
 if(resolved.value.properties||variant.properties)merged.properties={...resolved.value.properties,...variant.properties};
 if(resolved.value.required||variant.required)merged.required=[...new Set([...(resolved.value.required||[]),...(variant.required||[])])];
 return merged;
});
const type=computed(()=>fieldType(schema.value,props.modelValue)), present=computed(()=>props.modelValue!==undefined);
const fields=computed(()=>Object.entries(schema.value.properties||{}).filter(([,field])=>!Object.hasOwn(field,'const')||!variants.value.length).map(([key,field])=>({key,field})));
const isRequired=(key:string)=>schema.value.required?.includes(key)===true;
const object=computed(()=>record(props.modelValue));
const rows=computed(()=>Array.isArray(props.modelValue)?props.modelValue:[]);
const extras=computed(()=>Object.entries(object.value).filter(([key])=>!Object.hasOwn(schema.value.properties||{},key)));
const openObject=computed(()=>schema.value.additionalProperties===true||(!top&&!fields.value.length&&schema.value.additionalProperties===undefined&&!schema.value.patternProperties));
const canAddExtra=computed(()=>Boolean(openObject.value||typeof schema.value.additionalProperties==='object'||Object.keys(schema.value.patternProperties||{}).length));
const enumIndex=computed(()=>schema.value.enum?.findIndex(x=>Object.is(x,props.modelValue))??-1);
const readonly=computed(()=>schema.value.readOnly===true);
const password=computed(()=>schema.value.writeOnly||schema.value.format==='password'||/(^|[_-])(api[_-]?key|password|token|secret|credential)s?($|[_-])/i.test(props.fieldName||'')||/(apiKey|password|secret|credential|Token)s?$/.test(props.fieldName||''));
function set(value:unknown){emit('update:modelValue',value);}
function change(key:string,value:unknown){set(withField(object.value,key,value));}
function setRow(index:number,value:unknown){set(rows.value.map((row,i)=>i===index?(value??null):row));}
function inputValue(e:Event){return (e.target as HTMLInputElement).value;}
function setNumber(e:Event){const input=e.target as HTMLInputElement;set(input.value===''?undefined:input.valueAsNumber);}
function addExtra(){
 const key=extraName.value.trim();
 if(!key||Object.hasOwn(object.value,key)||Object.hasOwn(schema.value.properties||{},key)){extraError.value='请输入尚未使用的参数名。';return;}
 const field=customField(schema.value,key);
 if(!field&&!openObject.value){extraError.value='此参数名不在插件允许的范围内。';return;}
 change(key,field ? initialField(resolveSchema(field,props.root))??null : '');extraName.value='';extraError.value='';
}
function changeVariant(e:Event){
 const index=Number(inputValue(e)), next=variants.value[index];
 if(!next)return;
 choice.value=index;
 const variantType=fieldType(next);
 if(variantType==='object'){
  let result=matchesType('object',props.modelValue)?record(props.modelValue):{};
  for(const [key,field] of Object.entries(next.properties||{}))if(Object.hasOwn(field,'const'))result=withField(result,key,field.const);
  set(result);
 }else if(!matchesType(variantType,props.modelValue))set(initialField(next));
}
const typeLabels: Record<ValueType,string>={object:'分组',array:'列表',string:'文本',integer:'整数',number:'数值',boolean:'是 / 否',null:'空值'};
function changeType(e:Event){const selected=inputValue(e) as ValueType;if(selected)set(initialField({...schema.value,type:selected}));}
</script>
<template>
 <fieldset class="schema-field" :class="{'schema-group':!top&&['object','array'].includes(type||'')}" :disabled="readonly">
  <legend v-if="!top">{{label}}<small v-if="required">（必填）</small></legend>
  <small v-if="schema.description" class="muted">{{schema.description}}</small>
  <small v-if="schema['x-scope']" class="muted">{{schema['x-scope']==='GLOBAL'?'原生全局参数':'原生实例参数'}}</small>
  <label v-if="variants.length" class="field">配置方式
   <select :aria-label="label+'的配置方式'" :value="activeVariant<0?'':activeVariant" :disabled="hasMask(modelValue)" @change="changeVariant">
    <option value="" disabled>选择一种配置方式</option>
    <option v-for="(variant,index) in variants" :key="index" :value="index">{{variant.title||typeLabels[fieldType(variant)||'object']+' '+(index+1)}}</option>
   </select>
  </label>
  <label v-else-if="Array.isArray(schema.type)&&schema.type.length>1" class="field">填写方式
   <select :aria-label="label+'的填写方式'" :value="present?type:''" :disabled="hasMask(modelValue)" @change="changeType">
    <option value="" disabled>选择填写方式</option><option v-for="choiceType in schema.type" :key="choiceType" :value="choiceType">{{typeLabels[choiceType]}}</option>
   </select>
  </label>
  <span v-if="modelValue==='[已隐藏凭据]'" class="muted">已保存的凭据不会显示。<button v-if="password" type="button" @click="set('')">替换凭据</button></span>
  <template v-else-if="!variants.length||activeVariant>=0">
   <template v-if="Object.hasOwn(schema,'const')"><span>{{ String(schema.const) }}</span><button v-if="!present" type="button" @click="set(schema.const)">添加</button></template>
   <select v-else-if="schema.enum?.length" :aria-label="label" :value="enumIndex<0?'':enumIndex" :required="required&&validateActive" @change="set(inputValue($event)===''?undefined:schema.enum?.[Number(inputValue($event))])">
    <option value="" :disabled="required&&validateActive">{{enumIndex<0&&present?'保留当前值':'未设置'}}</option><option v-for="(option,index) in schema.enum" :key="index" :value="index">{{String(option)}}</option>
   </select>
   <template v-else-if="type==='object'">
    <button v-if="!top&&!present&&!required" type="button" @click="set({})">添加{{label}}</button>
    <template v-else>
     <PluginSchemaField v-for="{key,field} in fields" :key="key" :schema="field" :root="root" :label="fieldTitle(resolveSchema(field,root),key)" :field-name="key" :required="isRequired(key)" :validate-active="validateActive" :model-value="object[key]" @update:model-value="change(key,$event)"/>
     <div v-for="[key,current] in extras" :key="key" class="extra">
      <PluginSchemaField v-if="customField(schema,key)" :schema="customField(schema,key)!" :root="root" :label="key" :field-name="key" :model-value="current" :validate-active="validateActive" @update:model-value="change(key,$event)"/>
      <details v-else><summary>{{key}}（现有参数）</summary><StructuredValue :label="key" :model-value="current" @update:model-value="change(key,$event)"/></details>
      <button v-if="!hasMask(current)" type="button" @click="change(key,undefined)">移除参数</button>
     </div>
     <details v-if="canAddExtra"><summary>添加动态参数</summary><input v-model="extraName" aria-label="新参数名" placeholder="按插件说明填写名称" @keydown.enter.prevent="addExtra"><button type="button" @click="addExtra">添加</button><p v-if="extraError" role="alert">{{extraError}}</p></details>
    </template>
   </template>
   <template v-else-if="type==='array'">
    <div v-for="(item,index) in rows" :key="index" class="array-item">
     <PluginSchemaField :schema="schema.items||{}" :root="root" :label="'第 '+(index+1)+' 项'" :model-value="item" :required="true" :validate-active="validateActive" @update:model-value="setRow(index,$event)"/>
     <button type="button" :disabled="hasMask(rows)" @click="set(rows.filter((_,i)=>i!==index))">移除此项</button>
    </div>
    <button type="button" :disabled="schema.maxItems!==undefined&&rows.length>=schema.maxItems" @click="set([...rows, initialField(resolveSchema(schema.items||{},root))??null])">添加一项</button>
   </template>
   <select v-else-if="type==='boolean'" :aria-label="label" :value="present?String(modelValue):''" :required="required&&validateActive" @change="set(inputValue($event)===''?undefined:inputValue($event)==='true')"><option value="" :disabled="required&&validateActive">未设置</option><option value="true">是</option><option value="false">否</option></select>
   <input v-else-if="type==='integer'||type==='number'" :aria-label="label" type="number" :value="modelValue??''" :min="schema.minimum" :max="schema.maximum" :step="type==='integer'?1:'any'" :required="required&&validateActive" @input="setNumber">
   <input v-else-if="type==='string'" :aria-label="label" :type="password?'password':'text'" :value="modelValue??''" :pattern="schema.pattern" :minlength="schema.minLength" :maxlength="schema.maxLength" :required="required&&validateActive" autocomplete="off" @input="set(inputValue($event))">
   <button v-else-if="type==='null'" type="button" @click="set(null)">设为空值</button>
   <StructuredValue v-else :label="label" :model-value="modelValue" @update:model-value="set"/>
  </template>
  <button v-if="!top&&!required&&present&&!hasMask(modelValue)&&type!=='boolean'&&!schema.enum?.length" type="button" class="unset" @click="set(undefined)">清除设置</button>
 </fieldset>
</template>
<style scoped>
.schema-field{border:0; padding:7px 0;min-width:0;}.schema-field legend{font-weight:600;padding:0;}.schema-field>small{display:block;margin-bottom:6px;white-space:pre-line;}.schema-group{border:1px solid var(--line);border-radius:6px;padding:9px 12px;margin:8px 0;}.schema-group legend{padding:0 6px;}.schema-field input,.schema-field select{max-width:100%;}.array-item,.extra{padding:8px 10px;border:1px solid var(--line);border-radius:6px;margin-bottom:8px;}.unset{margin:6px 0 0 8px;}
</style>
