package com.ciic.platform;

import java.util.*;

/** Verifies the location of an OpenAI-compatible provider, without projecting any credentials. */
final class NativeProviderLocation {
 static final String NAME="ai-proxy.internal";
 private final String namespace;
 private final Map<String,Map<String,Object>> entries;

 private NativeProviderLocation(String namespace,Map<String,Map<String,Object>> entries){
  this.namespace=namespace;
  this.entries=entries;
 }

 static NativeProviderLocation read(CapabilityNativeAdapter api){
  String ns=api.connection.namespace;
  if(api.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return from(ns,null);
  try{return from(ns,api.request(api.connection.wasm()+NAME,"GET",null));}
  catch(ApiException e){
   // This is an optional cross-reference. An inaccessible object isn't evidence of ownership.
   return from(ns,null);
  }
 }

 static NativeProviderLocation from(String namespace,Map<String,Object> resource){
  var entries=new HashMap<String,Map<String,Object>>();
  var result=new NativeProviderLocation(namespace,entries);
  if(!officialPlugin(namespace,resource))return result;
  var config=GatewayInventory.map(GatewayInventory.map(resource.get("spec")).get("defaultConfig"));
  if(!(config.get("providers") instanceof List<?> providers))return result;
  var seen=new HashSet<String>();
  for(Object value:providers){
   var row=GatewayInventory.map(value);
   if(!(row.get("id") instanceof String id)||id.isBlank()||!seen.add(id)){
    entries.clear();
    return result;
   }
   if("openai".equals(row.get("type"))&&row.get("openaiCustomUrl") instanceof String endpoint)
    entries.put(id,Map.of("openaiCustomUrl",endpoint));
  }
  return result;
 }

 static boolean officialPlugin(String namespace,Map<String,Object> resource){
  if(resource==null||!"extensions.higress.io/v1alpha1".equals(resource.get("apiVersion"))||
     !"WasmPlugin".equals(resource.get("kind")))return false;
  var meta=GatewayInventory.map(resource.get("metadata"));
  var labels=GatewayInventory.map(meta.get("labels"));
  if(!NAME.equals(meta.get("name"))||!namespace.equals(meta.get("namespace"))||
     !(meta.get("uid") instanceof String uid)||uid.isBlank()||
     !"true".equals(labels.get("higress.io/internal"))||
     !"higress".equals(labels.get("higress.io/resource-definer"))||
     !"true".equals(labels.get("higress.io/wasm-plugin-built-in"))||
     !"ai-proxy".equals(labels.get("higress.io/wasm-plugin-name")))return false;
  return true;
 }

 Optional<Map<String,Object>> locate(Map<String,Object> provider){
  if(!(provider.get("name") instanceof String name)||Boolean.TRUE.equals(provider.get("platformManaged"))||
     !"openai".equals(provider.get("type")))return Optional.empty();
  var nativeEntry=entries.get(name);
  var form=GatewayInventory.map(provider.get("rawConfigs"));
  if(nativeEntry==null||!Objects.equals(nativeEntry.get("openaiCustomUrl"),form.get("openaiCustomUrl")))return Optional.empty();
  return Optional.of(Map.of("kind","WasmPlugin","namespace",namespace,"name",NAME,"scope","模型提供者","entry",name));
 }
}
