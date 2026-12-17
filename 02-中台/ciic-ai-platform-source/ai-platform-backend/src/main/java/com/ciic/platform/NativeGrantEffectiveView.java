package com.ciic.platform;

import java.util.*;
import org.springframework.stereotype.Service;

/** Read-time authorization view. It never rewrites grant records or gateway configuration. */
@Service final class NativeGrantEffectiveView {
 final GatewayInventory inventory;
 NativeGrantEffectiveView(GatewayInventory inventory){this.inventory=inventory;}

 static List<Map<String,Object>> unknown(List<Map<String,Object>> rows){
  return rows.stream().map(row->{var out=new LinkedHashMap<String,Object>(row);boolean nativeRow=out.remove("_nativeRoute")!=null;out.remove("_nativeUid");out.remove("_nativeKind");if(nativeRow)out.put("nativeAccessConfiguration","UNKNOWN");return Collections.unmodifiableMap(out);}).toList();
 }

 List<Map<String,Object>> enrich(List<Map<String,Object>> rows){
  if(rows.stream().noneMatch(x->x.get("_nativeRoute")!=null))return unknown(rows);
  List<Map<String,Object>> routes=null,plugins=null;
  try{routes=inventory.list(inventory.connection.ingress().replaceAll("/$",""));plugins=inventory.list(inventory.connection.wasm().replaceAll("/$",""));}
  catch(InterruptedException e){Thread.currentThread().interrupt();}catch(Exception ignored){}
  var result=new ArrayList<Map<String,Object>>();
  for(var row:rows){var out=new LinkedHashMap<String,Object>(row);
   String route=Objects.toString(out.remove("_nativeRoute"),""),uid=Objects.toString(out.remove("_nativeUid"),""),kind=Objects.toString(out.remove("_nativeKind"),"");
   if(!route.isBlank()){
    String status="UNKNOWN";
    if(routes!=null&&plugins!=null)try{status=effective(Objects.toString(row.get("applicationId"),""),route,uid,kind,routes,plugins);}catch(RuntimeException ignored){}
    out.put("nativeAccessConfiguration",status);
   }
   result.add(Collections.unmodifiableMap(out));
  }
  return List.copyOf(result);
 }

 static String effective(String app,String route,String uid,String kind,List<Map<String,Object>> routes,List<Map<String,Object>> plugins){
  if(!app.matches("app-[a-f0-9]{32}")||route.isBlank()||uid.isBlank())return "UNKNOWN";
  var physical=new HashMap<String,Map<String,Object>>();for(var value:routes){var m=GatewayInventory.map(value.get("metadata"));physical.put(Objects.toString(m.get("name"),""),m);}
  if(!uid.equals(GatewayInventory.map(physical.get(route)).get("uid")))return "UNAVAILABLE";
  var auth=plugins.stream().filter(p->Objects.toString(GatewayInventory.map(p.get("metadata")).get("name"),"").contains("key-auth")).toList();
  if(auth.size()!=1||!"key-auth.internal".equals(GatewayInventory.map(auth.getFirst().get("metadata")).get("name")))return "UNKNOWN";
  var spec=GatewayInventory.map(auth.getFirst().get("spec"));if(!(spec.get("matchRules") instanceof List<?> rules))return "UNKNOWN";
  boolean hasDomain=false;
  for(var raw:rules){
   if(!(raw instanceof Map<?,?>))return "UNKNOWN";var rule=GatewayInventory.map(raw);
   if(rule.containsKey("configDisable")&&!(rule.get("configDisable") instanceof Boolean))return "UNKNOWN";
   for(String key:List.of("ingress","domain","service"))if(rule.containsKey(key)){
    if(!(rule.get(key) instanceof List<?> values)||values.stream().anyMatch(x->!(x instanceof String)))return "UNKNOWN";
    if(key.equals("service")&&!values.isEmpty())return "UNKNOWN";
    if(key.equals("domain")&&!values.isEmpty())hasDomain=true;
   }
  }
  var targets=new ArrayList<String>();targets.add(route);
  if(kind.equals("ai-routes")&&route.startsWith("ai-route-")&&route.endsWith(".internal")){
   String fallback=route.substring(0,route.length()-".internal".length())+".fallback.internal";if(physical.containsKey(fallback))targets.add(fallback);
  }
  if(hasDomain&&!NativeDomainScope.supports(rules,targets))return "UNKNOWN";
  var states=new HashSet<String>();String consumer=NativeCredentialGateway.consumer(app);
  for(String target:targets){var config=GatewayNativeProjection.auth(target,List.of(),List.of(),auth);
   states.add(!Boolean.TRUE.equals(config.get("enabled"))?"UNRESTRICTED":GatewayConsoleOperations.strings(config.get("allowedConsumers")).contains(consumer)?"ALLOWED":"DENIED");
  }
  return states.size()==1?states.iterator().next():"PARTIAL";
 }
}
