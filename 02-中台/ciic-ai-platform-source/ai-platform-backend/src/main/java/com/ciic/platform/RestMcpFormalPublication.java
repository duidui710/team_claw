package com.ciic.platform;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static com.ciic.platform.CapabilityModels.Interface;

/** Convergence gate on the real release path for either default exact REST-to-MCP layout. */
final class RestMcpFormalPublication {
 private final CapabilityNativeAdapter n;
 RestMcpFormalPublication(CapabilityNativeAdapter n){this.n=n;}

 boolean usesObserver(Map<String,Object> job,Interface iface){
  return observerEnabled()&&eligible(job,iface);
 }

 private boolean observerEnabled(){return n.restMcpFormalObserver!=null&&n.restMcpFormalObserver.enabled();}

 private boolean eligible(Map<String,Object> job,Interface iface){
  return "RELEASE".equals(job.get("kind"))&&iface.restMcp()!=null&&iface.pathRewrite()==null
   &&NativePublicationReplicaGate.safePath(iface.path())&&iface.path().length()>1
   &&(McpRestNative.perToolPaths(iface.restMcp())||NativePublicationReplicaGate.safePath(iface.upstreamPath()))
   &&ConsoleRouteOptions.get(n.catalog,job.get("revision_id").toString(),iface.interfaceId()).isEmpty();
 }

 private static String fixedRewrite(Interface iface){
  return McpRestNative.perToolPaths(iface.restMcp())?null:iface.upstreamPath();
 }

 String marker(Map<String,Object> job,String name){
  return n.hashing.digest(List.of("rest-mcp-formal-publication",job.get("id"),name));
 }

 Map<String,Object> markRoute(Map<String,Object> job,Interface iface,boolean preview,Map<String,Object> route){
  if(!usesObserver(job,iface))return route;
  var name=preview?n.hidden(job,iface):n.stable(iface);
  var meta=GatewayInventory.map(route.get("metadata"));
  var annotations=GatewayInventory.map(meta.get("annotations"));
  var rewrite=fixedRewrite(iface);
  return RestMcpTransitionRoute.change(route,rewrite,rewrite,
   (String)annotations.get(CallGuidePublication.RESPONSE_HEADER),null,marker(job,name));
 }

 /** True only when this formal route was positively verified without a business-path request. */
 boolean verify(Map<String,Object> job,Interface iface,Runnable lease){
  return verify(job,iface,true,lease);
 }

 /** CLEANUP re-entry must reprove the formal path after preview has been removed. */
 void verifyAfterPreviewRetired(Map<String,Object> job,Interface iface,Runnable lease){
  verify(job,iface,false,lease);
 }

 private boolean verify(Map<String,Object> job,Interface iface,boolean includePreview,Runnable lease){
  if(!eligible(job,iface))return false;
  lease.run();
  String formal=n.stable(iface),stage=marker(job,formal);
  var formalDestination=receiptDestination(job,iface,formal,stage);
  if(formalDestination==null)return false;
  if(!observerEnabled())throw RestMcpFormalObserver.unavailable();
  boolean ordered=RestMcpOrderedRouteStage.requireFormalOnlyIfOrdered(n,job,formal);
  var mounts=new LinkedHashMap<String,RestMcpFormalObserver.Mount>();
  var rewrite=fixedRewrite(iface);
  mounts.put(formal,new RestMcpFormalObserver.Mount(iface.path(),stage,rewrite,formalDestination));
  var formatter=new McpRestNative(n);
  boolean legacyPreview=!ordered&&formatter.hasLegacyFormalPreview(job,iface);
  if(includePreview&&legacyPreview&&n.hasPublicationStep(job,n.legacyPreviewStep(iface))){
   String hidden=n.hidden(job,iface);
   mounts.put(hidden,new RestMcpFormalObserver.Mount(n.hiddenPath(job,iface),marker(job,hidden),rewrite,
    McpRestNative.PROBE_REGISTRY+".dns:9"));
  }
  if(legacyPreview&&!includePreview)
   formatter.dismountFormalPreview(job,iface,lease);
  n.restMcpFormalObserver.verify(formatter.name(iface,"formal",job),mounts,
   RestMcpFormalObserver.formatterDigest(formatter.config(job,iface)),lease);
  return true;
 }

 private String receiptDestination(Map<String,Object> job,Interface iface,String formal,String stage){
  // Derive the requirement from this job's sealed intent, not current process configuration
  // or a GET that could mistakenly adopt an administrator's edit. A restart cannot opt out.
  String id=(String)job.get("id"),key="stable:"+iface.interfaceId();
  var records=n.catalog.db.queryForList("""
   SELECT resource_path,state,encrypted_market_intent,encrypted_target FROM capability_native_step WHERE job_id=? AND step_key=?
   """,id,key);
  if(records.isEmpty()||records.getFirst().get("encrypted_market_intent")==null){
   if(observerEnabled())throw RestMcpFormalObserver.invalid();
   return null;
  }
  var entry=records.getFirst();
  if(!"APPLIED".equals(entry.get("state"))||!(n.ingress+formal).equals(entry.get("resource_path")))
   throw RestMcpFormalObserver.invalid();
  var intent=n.json.readValue(n.catalog.vault.decrypt((String)entry.get("encrypted_market_intent"),id+":"+key),Map.class);
  var meta=GatewayInventory.map(intent.get("metadata"));
  if(!formal.equals(meta.get("name")))throw RestMcpFormalObserver.invalid();
  var headers=GatewayInventory.map(meta.get("annotations")).get(CallGuidePublication.RESPONSE_HEADER);
  String directive=RestMcpRouteWitness.HEADER+" "+stage;
  if(headers instanceof String value&&value.lines().anyMatch(directive::equals)){
   if(!(entry.get("encrypted_target") instanceof String sealed))throw RestMcpFormalObserver.invalid();
   var target=n.json.readValue(n.catalog.vault.decrypt(sealed,id+":"+key),Map.class);
   var targetMeta=GatewayInventory.map(target.get("metadata"));
   var targetHeaders=GatewayInventory.map(targetMeta.get("annotations")).get(CallGuidePublication.RESPONSE_HEADER);
   if(!formal.equals(targetMeta.get("name"))||!(targetHeaders instanceof String observed)
      ||observed.lines().noneMatch(directive::equals))throw RestMcpFormalObserver.invalid();
   return RestMcpFormalObserver.destination(target);
  }
  if(observerEnabled())throw RestMcpFormalObserver.invalid();
  return null;
 }
}
