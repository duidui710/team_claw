package com.ciic.platform;

import java.util.*;

/** Prevent SDK writes which may reorder existing domain or service authentication rules. */
final class NativeScopedAuthGuard {
 private NativeScopedAuthGuard(){}

 static boolean unknown(List<Map<String,Object>> plugins){
  return unknown(plugins,"platform-directory-check");
 }
 static boolean unknown(List<Map<String,Object>> plugins,String name){
  String uid="directory-check";
  try{return !Set.of("ALLOWED","DENIED","UNRESTRICTED").contains(NativeGrantEffectiveView.effective("app-"+"0".repeat(32),name,uid,"routes",List.of(Map.of("metadata",Map.of("name",name,"uid",uid))),plugins));}catch(RuntimeException e){return true;}
 }

 static void requireSafe(List<Map<String,Object>> plugins){
  for(var plugin:plugins){
   var metadata=GatewayInventory.map(plugin.get("metadata"));
   if(!Objects.toString(metadata.get("name"),"").contains("key-auth"))continue;
   requireSafeSpec(GatewayInventory.map(plugin.get("spec")));
  }
 }

 /** The pinned native SDK unconditionally writes FAIL_OPEN on a route save. */
 static void requireNativeSdkSafe(List<Map<String,Object>> plugins){
  requireSafe(plugins);
  for(var plugin:plugins){
   if(!Objects.toString(GatewayInventory.map(plugin.get("metadata")).get("name"),"").contains("key-auth"))continue;
   if("FAIL_CLOSE".equals(GatewayInventory.map(plugin.get("spec")).get("failStrategy")))
    throw new ApiException(409,"NATIVE_AUTH_FAILURE_STRATEGY_CONFLICT","保存可能改变现有访问失败策略，请先核对权限配置");
  }
 }
 static boolean canEditSdk(List<Map<String,Object>> plugins){try{requireNativeSdkSafe(plugins);return true;}catch(ApiException e){return false;}}

 static void requireSafeSpec(Map<String,Object> spec){
  Object value=spec.get("matchRules");if(value==null)return;
  if(!(value instanceof List<?> rules))throw conflict();
  for(Object raw:rules){
   if(!(raw instanceof Map<?,?>))throw conflict();var rule=GatewayInventory.map(raw);
   for(String field:List.of("domain","service"))if(rule.containsKey(field)){
    if(!(rule.get(field) instanceof List<?> values)||values.stream().anyMatch(x->!(x instanceof String))||!values.isEmpty())throw conflict();
   }
  }
 }

 private static ApiException conflict(){return new ApiException(409,"NATIVE_AUTH_SCOPE_CONFLICT","现有域名或服务访问规则可能被本次操作改变，请先核对权限配置");}
}
