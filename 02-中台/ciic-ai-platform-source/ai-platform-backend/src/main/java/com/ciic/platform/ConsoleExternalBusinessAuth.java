package com.ciic.platform;

import java.util.*;

/** Read native MODEL/MCP authorization from the gateway rule which actually enforces it. */
final class ConsoleExternalBusinessAuth {
 private ConsoleExternalBusinessAuth(){}

 /** Keep the directory visible when an individual resource has ambiguous authorization.
  * Detail and write paths still use the strict projection and must not trust these rows. */
 static Map<String,Object> projectList(String kind,Map<String,Object> raw,List<Map<String,Object>> routes,List<Map<String,Object>> plugins,KeyVault vault){
  try{var out=project(kind,raw,routes,plugins,vault);if(!Boolean.TRUE.equals(raw.get("platformManaged"))&&(kind.equals("ai-routes")||"DIRECT_ROUTE".equals(raw.get("type")))&&!NativeScopedAuthGuard.canEditSdk(plugins)){out=new LinkedHashMap<>(out);out.put("platformEditBlocked",true);}return out;}catch(ApiException e){
   if(!Set.of("NATIVE_AUTH_UNAVAILABLE","NATIVE_AUTH_PARTIAL").contains(e.code))throw e;
   var out=new LinkedHashMap<String,Object>(raw);out.remove("authConfig");out.remove("consumerAuthInfo");
   out.put("platformAuthState","UNKNOWN");out.put("platformAuthMessage","访问权限待核实，暂不能编辑");return out;
  }
 }

 static Map<String,Object> project(String kind,Map<String,Object> raw,List<Map<String,Object>> routes,List<Map<String,Object>> plugins,KeyVault vault){
  if(Boolean.TRUE.equals(raw.get("platformManaged"))||kind.equals("mcp-servers")&&!"DIRECT_ROUTE".equals(raw.get("type")))return raw;
  String name=Objects.toString(raw.get("name"),"");if(name.isBlank())throw unavailable();
  var physical=new HashMap<String,Map<String,Object>>();for(var item:routes){var meta=GatewayInventory.map(item.get("metadata"));physical.put(Objects.toString(meta.get("name"),""),meta);}
  String prefix=kind.equals("ai-routes")?"ai-route-":"mcp-server-";
  String target=prefix+name+".internal",legacy=prefix+name;
  if(!kind.equals("ai-routes")&&physical.containsKey(legacy)){
   if(physical.containsKey(target))throw unavailable();target=legacy;
  }
  var meta=physical.get(target);if(meta==null)throw unavailable();String uid=Objects.toString(meta.get("uid"),"");
  String status=NativeGrantEffectiveView.effective("app-"+"0".repeat(32),target,uid,kind,routes,plugins);
  if(Set.of("UNKNOWN","UNAVAILABLE").contains(status))throw unavailable();
  var current=GatewayNativeProjection.auth(target,List.of(),List.of(),plugins);
  if(kind.equals("ai-routes")){
   String fallback=prefix+name+".fallback.internal";
   if(physical.containsKey(fallback)&&!current.equals(GatewayNativeProjection.auth(fallback,List.of(),List.of(),plugins)))throw new ApiException(409,"NATIVE_AUTH_PARTIAL","模型主入口与备用入口的授权不同，请先核对实际配置");
  }
  var out=new LinkedHashMap<String,Object>(raw);
  if(kind.equals("ai-routes")){
   var auth=new LinkedHashMap<String,Object>(GatewayInventory.map(raw.get("authConfig")));auth.putAll(current);out.put("authConfig",auth);
  }else{
   var auth=new LinkedHashMap<String,Object>(GatewayInventory.map(raw.get("consumerAuthInfo")));auth.put("enable",current.get("enabled"));auth.put("type","key-auth");auth.put("allowedConsumers",current.get("allowedConsumers"));out.put("consumerAuthInfo",auth);
  }
  out.put("version",ConfigurationVersion.of(vault,Map.of("route",raw,"authentication",current)));
  return out;
 }

 static Map<String,Object> nativeWrite(Map<String,Object> submitted,Map<String,Object> original,Map<String,Object> current){
  if(!Objects.equals(submitted.get("version"),current.get("version")))throw new ApiException(409,"VERSION_CONFLICT","接口授权已变化，请刷新后重新编辑");
  var result=new LinkedHashMap<String,Object>(submitted);result.put("version",original.get("version"));return result;
 }

 static ApiException unavailable(){return new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","无法确认接口的实际授权配置，请稍后重试");}
}
