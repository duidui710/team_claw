package com.ciic.platform;

import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Read the original AI declaration and runtime routes without a Console session or a market binding. */
final class NativeAiRoutePreview {
 private NativeAiRoutePreview(){}

 @FunctionalInterface interface Read { Map<String,Object> get(String name) throws Exception; }

 static String configName(String name){
  if(name==null||name.length()>54||!name.matches("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"))
   throw CapabilityModels.invalid("请输入原版 Higress 中的 AI 路由名称");
  return "ai-route-"+name;
 }

 static Map<String,Object> read(String name,String gateway,String namespace,String ingressClass,
                                 Read configMaps, Read ingresses, JsonMapper json)throws Exception{
  String configName=configName(name);
  var declaration=configMaps.get(configName);
  if(declaration==null)throw new ApiException(404,"NATIVE_AI_ROUTE_MISSING","未找到此名称的原生 AI 路由");
  var config=identity(declaration,"v1","ConfigMap",configName,gateway,namespace);
  if(!"ai-route".equals(GatewayInventory.map(GatewayInventory.map(declaration.get("metadata")).get("labels")).get("higress.io/config-map-type")))
   throw incomplete();
  Object raw=GatewayInventory.map(declaration.get("data")).get("data");
  if(!(raw instanceof String body)||body.isBlank()||body.length()>262144)throw incomplete();
  Map<?,?> route;
  try{route=json.readValue(body,Map.class);}catch(RuntimeException e){throw incomplete();}
  if(route==null||!name.equals(route.get("name")))throw incomplete();
  var fallback=GatewayInventory.map(route.get("fallbackConfig"));
  boolean fallbackExpected=Boolean.TRUE.equals(fallback.get("enabled"))&&fallback.get("upstreams") instanceof List<?> upstreams&&!upstreams.isEmpty();
  String mainName=configName+".internal", fallbackName=configName+".fallback.internal";
  var main=ingress(ingresses.get(mainName),mainName,gateway,namespace,ingressClass);
  var standbyResource=ingresses.get(fallbackName);
  if(fallbackExpected!=(standbyResource!=null))throw incomplete();
  var standby=standbyResource==null?Map.<String,Object>of():ingress(standbyResource,fallbackName,gateway,namespace,ingressClass);
  // Bracket the reads in reverse order to detect churn and same-name replacements.
  // This is a coherent read sample, not a transaction or an import token.
  var standbyAgain=ingresses.get(fallbackName);
  requireSame(standby.isEmpty()?null:GatewayInventory.map(standby.get("identity")),standbyAgain,"networking.k8s.io/v1","Ingress",fallbackName,gateway,namespace);
  requireSame(GatewayInventory.map(main.get("identity")),ingresses.get(mainName),"networking.k8s.io/v1","Ingress",mainName,gateway,namespace);
  requireSame(config,configMaps.get(configName),"v1","ConfigMap",configName,gateway,namespace);
  return Map.of("name",name,"declaration",config,"primary",main,"fallback",standby,"readOnly",true);
 }

 private static Map<String,Object> ingress(Map<String,Object> value,String name,String gateway,String namespace,String ingressClass){
  var id=identity(value,"networking.k8s.io/v1","Ingress",name,gateway,namespace);
  var facts=NativeIngressPreview.view(value,gateway,namespace,ingressClass,name);
  return Map.of("identity",id,"paths",facts.get("paths"),"ingressClass",facts.get("ingressClass"));
 }

 private static Map<String,Object> identity(Map<String,Object> doc,String api,String kind,String name,String gateway,String namespace){
  if(doc==null)throw incomplete();
  var meta=GatewayInventory.map(doc.get("metadata"));
  if(!api.equals(doc.get("apiVersion"))||!kind.equals(doc.get("kind"))||!name.equals(meta.get("name"))||
      !namespace.equals(meta.get("namespace"))||meta.get("deletionTimestamp")!=null||
      !(meta.get("uid") instanceof String uid)||uid.isBlank()||uid.length()>128||
      !(meta.get("resourceVersion") instanceof String version)||version.isBlank()||version.length()>128)throw incomplete();
  return Map.of("gateway",gateway,"namespace",namespace,"kind",kind,"name",name,"uid",uid,"resourceVersion",version);
 }

 private static void requireSame(Map<String,Object> before,Map<String,Object> after,String api,String kind,String name,String gateway,String namespace){
  if(!Objects.equals(before,after==null?null:identity(after,api,kind,name,gateway,namespace)))
   throw new ApiException(409,"NATIVE_AI_ROUTE_CHANGED","读取时原生 AI 路由有变化，请重新核对");
 }

 private static ApiException incomplete(){
  return new ApiException(409,"NATIVE_AI_ROUTE_INCOMPLETE","无法核实 AI 路由声明及其实际路由，请在原版 Higress 核对");
 }
}
