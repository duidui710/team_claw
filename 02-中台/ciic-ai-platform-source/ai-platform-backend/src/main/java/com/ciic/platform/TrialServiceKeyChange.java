package com.ciic.platform;

import java.util.*;
import tools.jackson.core.type.TypeReference;
import static com.ciic.platform.CapabilityModels.encode;

/** Verifies the candidate at the trial upstream before switching admission to it. */
final class TrialServiceKeyChange {
 record Target(String operationId,String interfaceId,String previousConsumer){}
 private final CapabilityNativeAdapter nativeApi;
 private final CapabilityCatalog catalog;

 TrialServiceKeyChange(CapabilityNativeAdapter nativeApi){
  this.nativeApi=nativeApi;
  this.catalog=nativeApi.catalog;
 }

 static void requireIdle(Map<String,Object> upstream){
  String phase=Objects.toString(upstream.get("serviceKeyState"),"");
  if(Set.of("INSTALLING","VERIFYING","REVERTING","DRAINING").contains(phase))
   throw new ApiException(409,"UPSTREAM_KEY_CHANGING","上一次联调 Key 切换仍在处理，请等待结果后再变更。");
 }

 static boolean reserve(CapabilityCatalog catalog,String actor,String upstream,String credential){
  String token=NativeServiceCredentials.bearerToken(credential);
  String candidate=NativeServiceCredentials.name(catalog,token);
  var targets=new ArrayList<Target>();
  for(var row:TrialPermissions.preparedUpstream(catalog,upstream)){
   String op=row.get("id").toString();
   var context=GatewayInventory.map(ConsoleRouteOptions.decodeObject(catalog.vault.decrypt(row.get("encrypted_context").toString(),op)));
   if(!Boolean.TRUE.equals(context.get("sharedServiceKey"))||!(context.get("gatewayKey") instanceof String previous))
    throw scopeConflict();
   String consumer=NativeServiceCredentials.name(catalog,previous);
   if(!consumer.equals(candidate)){
    TrialUpstreamKeyCheck.requestFor(catalog,op);
    targets.add(new Target(op,row.get("interface_id").toString(),consumer));
   }
  }
  if(targets.isEmpty())return false;
  String change=KeyVault.id("service-key");
  catalog.db.update("""
      INSERT INTO upstream_service_key_change(upstream_id,id,actor_id,phase,new_consumer,encrypted_credential,targets)
      VALUES(?,?,?,'INSTALLING',?,?,?)
      ON DUPLICATE KEY UPDATE id=VALUES(id),actor_id=VALUES(actor_id),phase=VALUES(phase),
        new_consumer=VALUES(new_consumer),encrypted_credential=VALUES(encrypted_credential),targets=VALUES(targets),
        error_code=NULL,next_run_at=CURRENT_TIMESTAMP(6)
      """,upstream,change,actor,candidate,catalog.vault.encrypt(credential,change),encode(targets));
  catalog.audit(actor,"upstream.service-key.reserve",upstream);
  return true;
 }

 boolean runOne(){
  var due=catalog.db.queryForList("""
      SELECT id FROM upstream_service_key_change
      WHERE phase IN ('INSTALLING','VERIFYING','REVERTING','DRAINING') AND next_run_at<=CURRENT_TIMESTAMP(6)
      ORDER BY next_run_at,id LIMIT 1
      """);
  if(due.isEmpty())return false;
  String id=due.getFirst().get("id").toString();
  try(var lease=new NativeMutationLease(catalog.db,catalog.tx).acquire(id)){
   var rows=catalog.db.queryForList("SELECT * FROM upstream_service_key_change WHERE id=? AND next_run_at<=CURRENT_TIMESTAMP(6)",id);
   if(rows.isEmpty())return true;
   var change=rows.getFirst();
   List<Target> targets=nativeApi.json.readValue(change.get("targets").toString(),new TypeReference<List<Target>>(){});
   String candidate=change.get("new_consumer").toString();
   String phase=change.get("phase").toString();
   if("INSTALLING".equals(phase))install(change,targets,candidate,lease);
   else if("VERIFYING".equals(phase)){
    // A previous worker may have sent the approved probe. Keep the old Key instead of replaying it.
    failVerification(id,TrialUpstreamKeyCheck.interrupted().code);
   }else if("REVERTING".equals(phase)){
    nativeApi.bindTarget();
    reconcile(targets.stream().filter(this::stillCurrent).toList(),candidate,null,true,lease);
    lease.renew();
    catalog.db.update("UPDATE upstream_service_key_change SET phase='FAILED' WHERE id=? AND phase='REVERTING'",id);
   }
   else if("DRAINING".equals(phase)){
    if(targets.stream().anyMatch(this::inFlight)){retry(id,null);return true;}
    nativeApi.bindTarget();
    // A replacement trial target owns its own rule and must keep its authorizations.
    reconcile(targets.stream().filter(this::stillCurrent).toList(),candidate,null,false,lease);
    lease.renew();
    catalog.db.update("UPDATE upstream_service_key_change SET phase='COMPLETE',error_code=NULL WHERE id=? AND phase='DRAINING'",id);
   }
  }catch(ApiException e){
   if("SERVICE_KEY_CONFLICT".equals(e.code)){
    // The collision is detected before preparing a native write.
    catalog.db.update("UPDATE upstream_service_key_change SET phase='FAILED',encrypted_credential=NULL,error_code=? WHERE id=? AND phase='INSTALLING'",e.code,id);
   }else retry(id,e.code);
  }catch(RuntimeException e){retry(id,"TRIAL_KEY_CHANGE_UNAVAILABLE");}
  return true;
 }

 private void install(Map<String,Object> change,List<Target> targets,String candidate,NativeMutationLease.Handle lease){
  String id=change.get("id").toString(),upstream=change.get("upstream_id").toString();
  String credential=catalog.vault.decrypt(change.get("encrypted_credential").toString(),id);
  String token=NativeServiceCredentials.bearerToken(credential);
  var current=targets.stream().filter(this::stillCurrent).toList();
  if(!current.isEmpty()){
   if(!nativeApi.enabled()||!nativeApi.autoCredentialProbe)
    throw new ApiException(503,"TRIAL_KEY_VERIFICATION_UNAVAILABLE","当前试用鉴权暂无法确认");
   nativeApi.bindTarget();
   reconcile(current,candidate,token,false,lease);
   lease.renew();
   new TrialGatewayReadiness(nativeApi).verify(token);
  }
  lease.renew();
  if(catalog.db.update("UPDATE upstream_service_key_change SET phase='VERIFYING',error_code=NULL WHERE id=? AND phase='INSTALLING'",id)!=1)return;
  try{
   if(current.isEmpty())throw new ApiException(409,"TRIAL_KEY_TARGET_CHANGED","试用目标已变化，请重新提交联调 Key");
   var check=new TrialUpstreamKeyCheck(nativeApi);
   for(var target:current){
    lease.renew();
    check.verify(target.operationId(),token);
   }
   lease.renew();
   switchKey(change,current,credential,token);
  }catch(ApiException e){failVerification(id,e.code);}
  catch(RuntimeException e){failVerification(id,"TRIAL_UPSTREAM_UNAVAILABLE");}
 }

 private void switchKey(Map<String,Object> change,List<Target> current,String credential,String token){
  String id=change.get("id").toString(),upstream=change.get("upstream_id").toString();
  catalog.tx.executeWithoutResult(s->{
   // Admission takes this gate before reading a trial's credentials and registering its lease.
   catalog.db.queryForMap("SELECT id FROM trial_runtime_gate WHERE id=1 FOR UPDATE");
   catalog.db.queryForMap("SELECT id FROM upstream WHERE id=? FOR UPDATE",upstream);
   var pending=catalog.db.queryForList("SELECT phase FROM upstream_service_key_change WHERE id=? AND phase='VERIFYING' FOR UPDATE",id);
   if(pending.isEmpty())return;
   for(var target:current){
    var job=catalog.db.queryForMap("SELECT encrypted_context FROM capability_job WHERE id=? AND state='SUCCEEDED' FOR UPDATE",target.operationId());
    var context=GatewayInventory.map(ConsoleRouteOptions.decodeObject(catalog.vault.decrypt(job.get("encrypted_context").toString(),target.operationId())));
    if(!(context.get("gatewayKey") instanceof String previous)
        ||!target.previousConsumer().equals(NativeServiceCredentials.name(catalog,previous)))throw scopeConflict();
    var next=new LinkedHashMap<>(context);
    next.put("gatewayKey",token);
    catalog.db.update("UPDATE capability_job SET encrypted_context=? WHERE id=?",catalog.vault.encrypt(encode(next),target.operationId()),target.operationId());
   }
   catalog.db.update("UPDATE upstream SET encrypted_credential=?,version=version+1 WHERE id=?",catalog.vault.encrypt(credential,upstream),upstream);
   catalog.db.update("""
       UPDATE upstream_service_key_change SET phase='DRAINING',encrypted_credential=NULL,error_code=NULL,
         next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?
       """,id);
   catalog.audit(change.get("actor_id").toString(),"upstream.service-key.update",upstream);
  });
 }

 private void failVerification(String id,String error){
  catalog.db.update("""
      UPDATE upstream_service_key_change SET phase='REVERTING',encrypted_credential=NULL,error_code=?,
        next_run_at=CURRENT_TIMESTAMP(6)
      WHERE id=? AND phase='VERIFYING'
      """,error,id);
 }

 private boolean stillCurrent(Target t){
  return catalog.db.queryForObject("""
      SELECT COUNT(*) FROM interface_trial_gateway g
      JOIN trial_gateway_preparation p ON p.revision_id=g.current_revision_id
      WHERE g.interface_id=? AND p.operation_id=?
      """,Integer.class,t.interfaceId(),t.operationId())>0;
 }

 private boolean inFlight(Target t){
  return catalog.db.queryForObject("""
      SELECT COUNT(*) FROM trial_execution_lease l JOIN trial_call_binding c ON c.call_id=l.call_id
      WHERE c.interface_id=? AND l.expires_at>UTC_TIMESTAMP(3)
        AND (l.service_key_consumer=? OR l.service_key_consumer IS NULL)
      """,Integer.class,t.interfaceId(),t.previousConsumer())>0;
 }

 private void reconcile(List<Target> targets,String candidate,String token,boolean reverting,NativeMutationLease.Handle lease){
  String path=nativeApi.wasm+nativeApi.connection.authPlugin;
  var current=nativeApi.request(path,"GET",null);
  if(current==null)throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","原生认证配置不可用");
  var labels=nativeApi.map(nativeApi.map(current.get("metadata")).getOrDefault("labels",Map.of()));
  if(!nativeApi.sharedAuthResource(path,current)&&!nativeApi.connection.managedBy.equals(labels.get("platform.ciic.com/managed-by")))
   throw scopeConflict();
  var target=nativeApi.copy(current);
  var spec=nativeApi.map(target.get("spec"));
  NativeScopedAuthGuard.requireSafeSpec(spec);
  nativeApi.requireSafeAuthSpec(spec);
  var config=nativeApi.map(spec.get("defaultConfig"));
  var rules=new ArrayList<Object>((List<?>)spec.getOrDefault("matchRules",List.of()));
  var trial=new TrialGatewayNative(nativeApi);
  for(var scope:targets){
   String previous=scope.previousConsumer();
   updateRule(rules,trial.routeName(scope.interfaceId()),reverting?candidate:previous,reverting?previous:candidate,token!=null);
  }
  String readiness=nativeApi.credentialProbeScope();
  if(token!=null){
   var consumers=new ArrayList<Map<String,Object>>();
   for(var item:(List<?>)config.getOrDefault("consumers",List.of()))consumers.add(nativeApi.map(item));
   NativeServiceCredentials.install(config,consumers,candidate,token);
   config.put("consumers",consumers);
   TrialGatewayReadiness.authorize(rules,readiness,candidate);
  }
  spec.put("matchRules",rules);
  if(token==null)NativeServiceCredentials.pruneUnused(spec,readiness);
  String desired=nativeApi.digest(target);
  if(desired.equals(nativeApi.digest(current)))return;
  lease.renew();
  // The current resourceVersion is part of target. A concurrent change is retried from fresh readback.
  nativeApi.request(path,"PUT",target);
  if(!desired.equals(nativeApi.digest(nativeApi.request(path,"GET",null))))
   throw new ApiException(503,"TRIAL_AUTH_PROPAGATING","试用鉴权配置尚未确认");
 }

 static void updateRule(List<Object> rules,String route,String previous,String candidate,boolean installing){
  var relevant=rules.stream().map(GatewayInventory::map)
      .filter(rule->GatewayConsoleOperations.strings(rule.get("ingress")).contains(route)).toList();
  if(relevant.isEmpty()&&!installing)return;
  if(relevant.size()!=1)throw scopeConflict();
  var rule=relevant.getFirst();
  if(!List.of(route).equals(rule.get("ingress"))||Boolean.TRUE.equals(rule.get("configDisable")))throw scopeConflict();
  var config=new LinkedHashMap<>(GatewayInventory.map(rule.get("config")));
  var allow=new TreeSet<>(GatewayConsoleOperations.strings(config.get("allow")));
  if(installing){
   if(!allow.contains(previous))throw scopeConflict();
   allow.add(candidate);
  }else{
   if(!allow.contains(candidate))return;
   allow.remove(previous);
  }
  config.put("allow",List.copyOf(allow));
  var replacement=new LinkedHashMap<>(rule);
  replacement.put("config",config);
  rules.set(rules.indexOf(rule),replacement);
 }

 private void retry(String id,String error){
  catalog.db.update("""
      UPDATE upstream_service_key_change SET error_code=CASE WHEN phase='REVERTING' THEN error_code ELSE ? END,
        next_run_at=TIMESTAMPADD(SECOND,2,CURRENT_TIMESTAMP(6))
      WHERE id=? AND phase IN ('INSTALLING','DRAINING','REVERTING')
      """,error,id);
 }
 private static ApiException scopeConflict(){
  return new ApiException(409,"TRIAL_KEY_SCOPE_CONFLICT","试用路由授权已变化，旧 Key 继续使用");
 }
}
