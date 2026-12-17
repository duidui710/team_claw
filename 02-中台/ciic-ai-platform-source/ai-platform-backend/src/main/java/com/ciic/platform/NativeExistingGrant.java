package com.ciic.platform;

import java.util.*;

/** Journalled change of application access on an existing native route. */
final class NativeExistingGrant {
 final CapabilityNativeAdapter n;final GatewayInventory inventory;
 NativeExistingGrant(CapabilityNativeAdapter n,GatewayInventory inventory){this.n=n;this.inventory=inventory;}

 void apply(Map<String,Object> job,Runnable lease){
  if(!n.sharedNativeAuth||!"key-auth.internal".equals(n.connection.authPlugin))throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","当前能力暂不支持应用授权");
  n.bindTarget();var context=n.context(job);
  String app=Objects.toString(context.get("applicationId"),"");String grant=Objects.toString(context.get("grantId"),"");
  if(!app.matches("app-[a-f0-9]{32}")||grant.isBlank()||!(context.get("nativeTargets") instanceof List<?> raw)||raw.isEmpty()||raw.size()>16)throw conflict();
  var targets=new ArrayList<NativeApplicationAuthorization.Target>();var expected=new LinkedHashMap<String,String>();
  for(var value:raw){var t=GatewayInventory.map(value);String name=Objects.toString(t.get("name"),""),uid=Objects.toString(t.get("uid"),"");
   if(name.isBlank()||uid.isBlank()||expected.putIfAbsent(name,uid)!=null)throw conflict();targets.add(new NativeApplicationAuthorization.Target(name,List.of(),List.of()));
  }
  var kind=Objects.toString(job.get("kind"),"");if(!Set.of("GRANT","REVOKE").contains(kind))throw conflict();
  boolean adding=kind.equals("GRANT");
  validateTargets(expected);validateSingleAuth();
  // Another still-active grant for this same app keeps access after this grant is revoked.
  if(!adding&&n.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_grant WHERE capability_id=? AND app_id=? AND id<>? AND state IN ('ACTIVE','APPLYING')",Integer.class,job.get("capability_id"),app,grant)>0)return;
  String path=n.wasm+n.connection.authPlugin;
  if(n.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND step_key='native-existing-auth'",Integer.class,job.get("id"))==0){
   if(adding)validateTargets(expected,true);
   verifyApproval(context,n.request(path,"GET",null),expected.keySet());
  }
  var windows=new NativeExistingGrantWindows(n);
  if(adding)windows.prepare(job,expected,app,lease);
  n.step(job,"native-existing-auth",path,current->{
   // Check the very object which becomes the CAS baseline, not the earlier preflight read.
   verifyApproval(context,current,expected.keySet());
   validateTargets(expected,adding);validateSingleAuth();
   var spec=GatewayInventory.map(current.get("spec"));n.requireSafeAuthSpec(spec);
   if(!(spec.get("matchRules") instanceof List<?>))throw conflict();
   return NativeApplicationAuthorization.change(current,targets,NativeCredentialGateway.consumer(app),adding);
  },true,lease);
  try{
   validateTargets(expected,adding);validateSingleAuth();
   var recorded=n.catalog.db.queryForMap("SELECT resource_uid,desired_digest FROM capability_native_step WHERE job_id=? AND step_key='native-existing-auth'",job.get("id"));
   var actual=n.request(path,"GET",null);
   if(!Objects.equals(recorded.get("resource_uid"),n.uid(actual))||!Objects.equals(recorded.get("desired_digest"),n.digest(actual)))throw new ApiException(409,"NATIVE_DRIFT","授权配置在确认时发生变化");
   windows.finish(job,expected,lease);
  }catch(ApiException failure){
   try{n.rollback(job,lease);}catch(ApiException rollback){throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","接口变化后无法自动恢复授权配置，请核对");}
   throw failure;
  }
 }

 /** Includes plugin runtime/defaults; only independent, explicit route rules are ignored. */
 String approvalDigest(Map<String,Object> auth,Set<String> routes){
  var config=new LinkedHashMap<>(GatewayInventory.map(auth.get("spec")));
  // Other selector forms can change effective authorization even without naming this route.
  var rules=config.get("matchRules");
  if(!(rules instanceof List<?> entries))throw conflict();
  for(var entry:entries){
   var rule=GatewayInventory.map(entry);
   if(!(rule.get("ingress") instanceof List<?> names)||names.isEmpty()||
      names.stream().anyMatch(name->!(name instanceof String value)||value.isBlank())||
      !Set.of("ingress","config","configDisable").containsAll(rule.keySet()))throw conflict();
  }
  config.put("matchRules",NativeSharedRouteRules.select(auth,routes));
  return n.hashing.digest(config);
 }

 private void verifyApproval(Map<String,Object> context,Map<String,Object> auth,Set<String> routes){
  if(auth!=null&&n.uid(auth)!=null&&Objects.equals(context.get("authUid"),n.uid(auth))){
   if(context.containsKey("authScopeDigest")){
    if(Objects.equals(context.get("authScopeDigest"),approvalDigest(auth,routes)))return;
   }else if(Objects.equals(context.get("authRulesDigest"),n.hashing.digest(GatewayInventory.map(auth.get("spec")).get("matchRules"))))return;
  }
  throw new ApiException(409,"NATIVE_DRIFT","审核涉及的授权范围已变化，请重新核对");
 }

 void validateTargets(Map<String,String> expected){
  validateTargets(expected,false);
 }

 void validateTargets(Map<String,String> expected,boolean adding){
  try{
   var actual=new HashMap<String,Map<String,Object>>();
   for(var route:inventory.list(n.connection.ingress().replaceAll("/$",""))){var meta=GatewayInventory.map(route.get("metadata"));String name=Objects.toString(meta.get("name"),"");if(expected.containsKey(name))actual.put(name,route);}
   for(var entry:expected.entrySet()){
    String name=entry.getKey(),uid=entry.getValue();var route=actual.get(name);
    var metadata=route==null?Map.<String,Object>of():GatewayInventory.map(route.get("metadata"));
    if(!uid.equals(metadata.get("uid"))||GatewayInventory.map(metadata.get("labels")).containsKey("platform.ciic.com/capability"))throw new ApiException(409,"NATIVE_IDENTITY_CHANGED","接口已被替换或转为其他能力，请重新核对");
    if(adding&&"MCP".equals(NativeDirectoryIdentity.ingressType(name))&&!NativeMcpConnection.streamableIngress(route,name,uid))throw NativeMcpConnection.applicationUnsupported();
   }
  }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"NATIVE_INTERRUPTED","读取接口身份中断");}catch(Exception e){throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","暂时无法核对接口身份");}
 }

 void validateSingleAuth(){
  try{
   var names=inventory.list(n.connection.wasm().replaceAll("/$","")).stream().map(x->GatewayInventory.map(x.get("metadata"))).map(x->Objects.toString(x.get("name"),"")).filter(x->x.contains("key-auth")).toList();
   if(!names.equals(List.of(n.connection.authPlugin)))throw conflict();
  }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"NATIVE_INTERRUPTED","读取鉴权配置中断");}catch(Exception e){throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","暂时无法核对鉴权配置");}
 }
 private static ApiException conflict(){return new ApiException(409,"NATIVE_AUTH_SCOPE_CONFLICT","现有授权范围无法安全自动修改，请核对实际配置");}
}
