package com.ciic.platform;

import java.util.*;

/** Pure, conservative edits to the existing native Key authorization resource.
 * The caller must hold the native mutation lease, verify route UIDs, and journal/CAS the write. */
final class NativeApplicationAuthorization {
 record Target(String name,List<String> domains,List<String> services){}
 private static final String EMPTY="platform-deny-ungranted";

 static Map<String,Object> change(Map<String,Object> current,List<Target> targets,String consumer,boolean add){
  if(current==null||targets==null||targets.isEmpty()||consumer==null||!consumer.matches("platform-[a-f0-9]{32}"))throw conflict();
  var unique=new HashSet<String>();
  for(var t:targets)if(t==null||!routeName(t.name())||t.domains()==null||t.services()==null||!unique.add(t.name()))throw conflict();
  var metadata=GatewayInventory.map(current.get("metadata"));
  if(!"key-auth.internal".equals(metadata.get("name")))throw conflict();
  var spec=GatewayInventory.map(current.get("spec"));
  if(Boolean.TRUE.equals(spec.get("defaultConfigDisable"))||!(spec.get("matchRules") instanceof List<?> rules))throw conflict();
  boolean otherScope=rules.stream().map(GatewayInventory::map).anyMatch(rule->!GatewayConsoleOperations.strings(rule.get("domain")).isEmpty()||!GatewayConsoleOperations.strings(rule.get("service")).isEmpty());
  if(otherScope&&!NativeDomainScope.supports(rules,targets.stream().map(Target::name).toList()))throw conflict();
  if(add&&!hasCredential(spec,consumer))throw new ApiException(409,"APPLICATION_KEY_NOT_READY","应用Key尚未在原生鉴权中生效");

  var matches=new HashMap<Integer,List<Target>>();
  for(var t:targets){
   int found=-1;
   for(int i=0;i<rules.size();i++){
    var rule=GatewayInventory.map(rules.get(i));
    if(otherScope&&!GatewayConsoleOperations.strings(rule.get("domain")).isEmpty())continue;
    if(!GatewayNativeProjection.matches(rule,t.name(),t.domains(),t.services()))continue;
    // Overlapping selectors cannot be changed safely without understanding their precedence.
    if(found!=-1||!onlyExplicitIngressRule(rule))throw conflict();
    found=i;
   }
   if(found<0)throw conflict();
   matches.computeIfAbsent(found,k->new ArrayList<>()).add(t);
  }

  var target=GatewayInventory.map(ConsoleRouteOptions.decodeObject(CapabilityModels.encode(current)));
  var updatedSpec=new LinkedHashMap<>(GatewayInventory.map(target.get("spec")));
  var updatedRules=new ArrayList<Object>();var copiedRules=(List<?>)updatedSpec.get("matchRules");
  for(int i=0;i<copiedRules.size();i++){
   var raw=GatewayInventory.map(copiedRules.get(i));var selected=matches.get(i);
   if(selected==null){updatedRules.add(raw);continue;}
   var currentAllow=GatewayConsoleOperations.strings(GatewayInventory.map(raw.get("config")).get("allow"));
   if(currentAllow.contains(consumer)==add){updatedRules.add(raw);continue;}
   var selectedNames=selected.stream().map(Target::name).toList();
   var remaining=GatewayConsoleOperations.strings(raw.get("ingress")).stream().filter(x->!selectedNames.contains(x)).toList();
   if(!remaining.isEmpty()){var original=new LinkedHashMap<>(raw);original.put("ingress",remaining);updatedRules.add(original);}
   var edited=new LinkedHashMap<>(raw);edited.put("ingress",selectedNames);
   var cfg=new LinkedHashMap<>(GatewayInventory.map(raw.get("config")));
   var allowed=new ArrayList<>(GatewayConsoleOperations.strings(cfg.get("allow")));
   if(add){if(!allowed.contains(consumer))allowed.add(consumer);}else allowed.removeIf(consumer::equals);
   if(allowed.isEmpty()){
    if(hasNamedConsumer(spec,EMPTY))throw conflict();
    allowed.add(EMPTY);
   }
   cfg.put("allow",allowed);edited.put("config",cfg);updatedRules.add(edited);
  }
  updatedSpec.put("matchRules",updatedRules);target.put("spec",updatedSpec);return target;
 }

 private static boolean routeName(String name){return name!=null&&name.length()<=253&&Arrays.stream(name.split("\\.",-1)).allMatch(NativeGatewayConnection::dns);}

 private static boolean onlyExplicitIngressRule(Map<String,Object> rule){
  if(!Set.of("ingress","config","configDisable").containsAll(rule.keySet())||Boolean.TRUE.equals(rule.get("configDisable")))return false;
  if(rule.containsKey("configDisable")&&!(rule.get("configDisable") instanceof Boolean))return false;
  if(!(rule.get("ingress") instanceof List<?> ingress)||ingress.isEmpty()||ingress.stream().anyMatch(x->!(x instanceof String)))return false;
  var cfg=GatewayInventory.map(rule.get("config"));
  return cfg.get("allow") instanceof List<?> allow&&allow.stream().allMatch(x->x instanceof String s&&!s.isBlank())&&new HashSet<>(allow).size()==allow.size();
 }

 private static boolean hasCredential(Map<String,Object> spec,String consumer){
  var defaults=GatewayInventory.map(spec.get("defaultConfig"));
  if(!(defaults.get("consumers") instanceof List<?> values))return false;
  int found=0;
  for(var raw:values){var entry=GatewayInventory.map(raw);if(!consumer.equals(entry.get("name")))continue;found++;
   if(!Boolean.TRUE.equals(entry.get("in_header"))||!GatewayConsoleOperations.strings(entry.get("keys")).stream().anyMatch("Authorization"::equalsIgnoreCase)||!(entry.get("credentials") instanceof List<?> keys)||keys.isEmpty()||keys.stream().anyMatch(x->!(x instanceof String value)||!value.startsWith("Bearer ")||value.length()<=7))return false;
  }
  return found==1;
 }

 private static boolean hasNamedConsumer(Map<String,Object> spec,String name){
  var defaults=GatewayInventory.map(spec.get("defaultConfig"));
  return defaults.get("consumers") instanceof List<?> values&&values.stream().map(GatewayInventory::map).anyMatch(entry->name.equals(entry.get("name")));
 }

 private static ApiException conflict(){return new ApiException(409,"NATIVE_AUTH_SCOPE_CONFLICT","现有授权范围无法安全自动修改，请核对实际配置");}
}
