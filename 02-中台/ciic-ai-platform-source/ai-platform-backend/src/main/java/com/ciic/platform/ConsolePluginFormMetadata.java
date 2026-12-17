package com.ciic.platform;

import java.util.*;
import java.io.IOException;
import tools.jackson.databind.json.JsonMapper;

/** Forward only form metadata, never the example configuration, current settings or credentials. */
final class ConsolePluginFormMetadata {
 private ConsolePluginFormMetadata(){}
 private static final JsonMapper JSON=JsonMapper.builder().build();
 static Map<String,Object> forPlugin(String plugin,Map<String,Object> source){
  var result=copy(source);
  if(plugin.equals("ai-load-balancer")&&GatewayInventory.map(result.get("properties")).isEmpty())
   return extension("ai-load-balancer");
  if(plugin.equals("transformer")&&!result.isEmpty()){
   var extra=extension("transformer");
   result.put("components",extra.get("components"));
   var properties=new LinkedHashMap<>(GatewayInventory.map(result.get("properties")));
   GatewayInventory.map(extra.get("properties")).forEach(properties::putIfAbsent);
   result.put("properties",properties);
  }
  return result;
 }
 private static Map<String,Object> extension(String plugin){
  // Versioned supplemental fields for the bundled Higress 2.2.5 plugin catalog.
  try(var in=ConsolePluginFormMetadata.class.getResourceAsStream("/plugin-forms/higress-2.2.5/"+plugin+".json")){
   if(in==null)throw new IllegalStateException("Missing market plugin form: "+plugin);
   return GatewayInventory.map(JSON.readValue(in,Map.class));
  }catch(IOException e){throw new IllegalStateException("Cannot load market plugin form: "+plugin,e);}
 }
 /** A saved out-of-scope value can be preserved, but must not be changed by an instance edit. */
 static void requireInstanceFields(Map<String,Object> form,Map<String,Object> before,Map<String,Object> after){
  GatewayInventory.map(form.get("properties")).forEach((name,value)->{
   var field=GatewayInventory.map(value);
   if("GLOBAL".equals(field.get("x-scope"))&&(before.containsKey(name)!=after.containsKey(name)||!Objects.equals(before.get(name),after.get(name))))
    throw new ApiException(422,"PLUGIN_FIELD_REQUIRES_GLOBAL_SCOPE","此插件包含仅可在全局配置的参数，请切换到全局编辑");
  });
 }
 private static final Set<String> TEXT=Set.of("title","description","type","format","pattern","$ref");
 private static final Set<String> RULES=Set.of("minLength","maxLength","minimum","maximum","exclusiveMinimum","exclusiveMaximum","multipleOf","minItems","maxItems","minProperties","maxProperties","uniqueItems","readOnly","writeOnly","deprecated");
 static Map<String,Object> copy(Map<String,Object> source){return copy(source,0,new int[]{0});}
 private static Map<String,Object> copy(Map<String,Object> source,int depth,int[] nodes){
  if(depth>24||++nodes[0]>8000)throw new ApiException(503,"PLUGIN_FORM_TOO_LARGE","此插件的表单字段超过读取上限");
  var out=new LinkedHashMap<String,Object>();
  source.forEach((key,value)->{
   if(TEXT.contains(key)&&value instanceof String text)out.put(key,text);
   if(RULES.contains(key)&&(value instanceof Number||value instanceof Boolean))out.put(key,value);
   if(Set.of("enum","required","type").contains(key)&&value instanceof List<?> values)out.put(key,values.stream().filter(x->x==null||x instanceof String||x instanceof Number||x instanceof Boolean).toList());
   if("const".equals(key)&&(value==null||value instanceof String||value instanceof Number||value instanceof Boolean))out.put(key,value);
   if(Set.of("properties","patternProperties","definitions","$defs").contains(key)&&value instanceof Map<?,?>){
    var fields=new LinkedHashMap<String,Object>();GatewayInventory.map(value).forEach((name,child)->{if(child instanceof Map<?,?>)fields.put(name,copy(GatewayInventory.map(child),depth+1,nodes));});out.put(key,fields);
   }
   if(Set.of("items","additionalProperties").contains(key)){
    if(value instanceof Map<?,?>)out.put(key,copy(GatewayInventory.map(value),depth+1,nodes));
    else if(value instanceof Boolean)out.put(key,value);
   }
   if(Set.of("oneOf","anyOf","allOf").contains(key)&&value instanceof List<?> items)out.put(key,items.stream().filter(Map.class::isInstance).map(i->copy(GatewayInventory.map(i),depth+1,nodes)).toList());
  });
  for(String key:List.of("title","description")){
   var localized=GatewayInventory.map(source.get("x-"+key+"-i18n")).get("zh-CN");
   if(localized instanceof String value&&!value.isBlank())out.put(key,value);
  }
  Object scope=source.get("x-scope");
  if("GLOBAL".equals(scope)||"INSTANCE".equals(scope))out.put("x-scope",scope);
  return out;
 }
}
