package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Browser trials for market-owned publications. They use the same route and authorization as callers. */
final class PublishedTrial {
 static final long POLICY_VERSION=0; // Persisted permits: historical trial policies start at 1.
 static final int MAX_BYTES=1048576, TTL_SECONDS=60;
 private static final Set<String> ACTIVE_PROTOCOLS=Set.of("GET","POST");
 private PublishedTrial(){}

 static boolean eligible(Interface route){
  if(route.protocol()==CapturePlans.Protocol.MCP_LEGACY_HTTP_SSE || route.probe()==null
      || !ACTIVE_PROTOCOLS.contains(route.probe().method()))return false;
  if(route.protocol().selectsModel() && TrialModelRequest.publishedModel(route)==null)return false;
  try{path(route.path());}catch(ApiException invalid){return false;}
  return true;
 }
 static void path(String path){
  CapturePlans.validateRoute(path,CapturePlans.Protocol.HTTP);
  if(path.equals("/_platform_trial")||path.startsWith("/_platform_trial/")
     ||path.equals("/_platform_preflight")||path.startsWith("/_platform_preflight/"))throw unavailable();
 }
 static boolean serving(Map<String,Object> capability){
  return "PUBLISHED".equals(capability.get("status")) && capability.get("active_revision_id")!=null && capability.get("active_operation_id")==null;
 }
 static boolean hasRoute(CapabilityCatalog catalog,String cap,Interface route){
  String name=CapabilityNativeAdapter.stableName(route);
  if(MarketNativeAiRoute.uses(route))return catalog.db.queryForObject("""
      SELECT EXISTS(SELECT 1 FROM capability_native_binding
        WHERE capability_id=? AND resource_uid IS NOT NULL AND resource_path=?)
      """,Boolean.class,cap,MarketNativeAiRoute.path(name));
  String suffix="/ingresses/"+name;
  return catalog.db.queryForObject("""
      SELECT EXISTS(SELECT 1 FROM capability_native_binding
        WHERE capability_id=? AND resource_uid IS NOT NULL AND RIGHT(resource_path,LENGTH(?))=?)
      """,Boolean.class,cap,suffix,suffix);
 }
 static boolean authorized(CapabilityCatalog catalog,String cap,Interface route){
  var identity=MarketTrialConsumer.formal(catalog,route);
  if(identity==null)return false;
  var rows=catalog.db.queryForList("""
      SELECT s.job_id,s.encrypted_target FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id
      WHERE j.capability_id=? AND j.state='SUCCEEDED' AND j.kind IN ('RELEASE','GRANT','REVOKE')
        AND s.step_key='final-auth' AND s.state='APPLIED' ORDER BY s.sequence_id DESC LIMIT 1
      """,cap);
  if(rows.isEmpty())return false;
  var row=rows.getFirst();
  var recorded=GatewayInventory.map(ConsoleRouteOptions.decodeObject(catalog.vault.decrypt((String)row.get("encrypted_target"),row.get("job_id")+":final-auth")));
  return permits(recorded,CapabilityNativeAdapter.stableName(route),identity.consumer());
 }
 static boolean permits(Map<?,?> resource,String route,String consumer){
  var spec=GatewayInventory.map(resource.get("spec"));
  for(var raw:(List<?>)spec.getOrDefault("matchRules",List.of())){
   var rule=GatewayInventory.map(raw);
   if(GatewayConsoleOperations.strings(rule.get("ingress")).contains(route)){
    return !Boolean.TRUE.equals(rule.get("configDisable"))
      && GatewayConsoleOperations.strings(GatewayInventory.map(rule.get("config")).get("allow")).contains(consumer);
   }
  }
  return false;
 }
 static boolean isPermit(Map<String,Object> permit){
  return permit.get("policyVersion") instanceof Number n && n.longValue()==POLICY_VERSION;
 }
 static boolean recordedPermit(Map<String,Object> permit){
  return permit.get("policy_version") instanceof Number n && n.longValue()==POLICY_VERSION;
 }
 static boolean sideEffect(Interface route){return !route.protocol().selectsModel()&&!"GET".equals(route.probe().method());}
 static ApiException separateSetupRemoved(){return new ApiException(409,"TRIAL_USES_PUBLISHED_ROUTE","正式接口上线后自动复用，无需单独配置试用");}
 static ApiException unavailable(){return new ApiException(409,"TRIAL_TARGET_UNAVAILABLE","当前正式接口不可试用，请核对上线状态与上游鉴权");}
}
