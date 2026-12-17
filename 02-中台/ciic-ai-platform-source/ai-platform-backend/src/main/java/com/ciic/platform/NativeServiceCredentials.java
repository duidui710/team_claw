package com.ciic.platform;

import java.util.*;

/** Server-held upstream keys can share a native identity, with access granted per managed route. */
final class NativeServiceCredentials {
 private static final String PREFIX="platform-service-check-";

 private NativeServiceCredentials(){}

 static String bearerToken(String authorization){
  if(authorization==null||!authorization.matches("Bearer [A-Za-z0-9._~+/\\-]{1,256}=*")||authorization.length()>263)
   throw CapabilityModels.invalid("联调凭据须为有效的 Bearer Key");
  return authorization.substring(7);
 }
 static String forUpstream(CapabilityCatalog catalog,String id){
  var upstream=catalog.db.queryForMap("SELECT auth_mode,encrypted_credential FROM upstream WHERE id=?",id);
  if(!"PASS_THROUGH".equals(upstream.get("auth_mode"))||upstream.get("encrypted_credential")==null)return null;
  return bearerToken(catalog.vault.decrypt(upstream.get("encrypted_credential").toString(),id));
 }
 static String name(CapabilityCatalog catalog,String token){
  return PREFIX+catalog.vault.fingerprint(PREFIX+token).substring(0,32);
 }
 static boolean shared(String name){return name!=null&&name.startsWith(PREFIX);}
 static Map<String,Object> consumer(String name,String token){
  return Map.of("name",name,"credentials",List.of("Bearer "+token),"in_header",true,"in_query",false,"keys",List.of("Authorization"));
 }
 static void install(Map<String,Object> config,List<Map<String,Object>> consumers,String name,String token){
  if(!Boolean.FALSE.equals(config.get("global_auth"))||GatewayConsoleOperations.strings(config.get("allow")).contains(name))throw conflict();
  var desired=consumer(name,token);
  boolean found=false;
  for(var current:consumers){
   if(name.equals(current.get("name"))){
    if(found||!desired.equals(current))throw conflict();
    found=true;
   }else if(GatewayConsoleOperations.strings(current.get("credentials")).contains("Bearer "+token)){
    throw new ApiException(409,"SERVICE_KEY_CONFLICT","这把联调 Key 已登记为其他身份，请使用 MaaS 的联调服务账号 Key");
   }
  }
  if(!found)consumers.add(desired);
 }

 /** The credential readiness route does not keep a service identity alive. */
 static void pruneUnused(Map<String,Object> spec,String readinessRoute){
  var config=GatewayInventory.map(spec.get("defaultConfig"));
  var consumers=(List<?>)config.getOrDefault("consumers",List.of());
  var removable=new HashSet<String>();
  for(var raw:consumers){
   String name=Objects.toString(GatewayInventory.map(raw).get("name"),"");
   if(shared(name))removable.add(name);
  }
  if(removable.isEmpty())return;
  removable.removeAll(GatewayConsoleOperations.strings(config.get("allow")));
  var rules=(List<?>)spec.getOrDefault("matchRules",List.of());
  for(var raw:rules){
   var rule=GatewayInventory.map(raw);
   if(!readiness(rule,readinessRoute))
    removable.removeAll(GatewayConsoleOperations.strings(GatewayInventory.map(rule.get("config")).get("allow")));
  }
  if(removable.isEmpty())return;
  var nextRules=new ArrayList<Object>();
  for(var raw:rules){
   var rule=GatewayInventory.map(raw);
   if(!readiness(rule,readinessRoute)){nextRules.add(raw);continue;}
   var ruleConfig=GatewayInventory.map(rule.get("config"));
   var allow=GatewayConsoleOperations.strings(ruleConfig.get("allow"));
   var retained=allow.stream().filter(name->!removable.contains(name)).toList();
   if(retained.size()==allow.size()){nextRules.add(raw);continue;}
   if(retained.isEmpty())throw conflict();
   var nextConfig=new LinkedHashMap<>(ruleConfig);
   nextConfig.put("allow",retained);
   var nextRule=new LinkedHashMap<>(rule);
   nextRule.put("config",nextConfig);
   nextRules.add(nextRule);
  }
  var nextConfig=new LinkedHashMap<>(config);
  nextConfig.put("consumers",consumers.stream().filter(raw->!removable.contains(GatewayInventory.map(raw).get("name"))).toList());
  spec.put("defaultConfig",nextConfig);
  spec.put("matchRules",nextRules);
 }
 private static boolean readiness(Map<String,Object> rule,String route){
  return !route.isBlank()&&List.of(route).equals(rule.get("ingress"))
    &&GatewayConsoleOperations.strings(rule.get("domain")).isEmpty()
    &&GatewayConsoleOperations.strings(rule.get("service")).isEmpty();
 }
 private static ApiException conflict(){
  return new ApiException(409,"SERVICE_KEY_SCOPE_CONFLICT","联调 Key 需要独立的路由级授权");
 }
}
