package com.ciic.platform;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Removes only this job's internal selectors after the entire mount has stopped serving.
 * The route observation is an independent deployment witness, not a second GET against /sse.
 * This stage belongs only to the separate legacy publication flow. */
final class LegacyMcpPreviewRules {
 static final String PHASE=LegacyMcpPreviewRemoval.NEXT;
 static final String NEXT="LEGACY_FINAL_VERIFY";
 @FunctionalInterface interface RouteConvergence {
  /** Throw unless the identity and full-route absence are proved for every approved replica. */
  Set<String> requireAbsent(LegacyMcpReplicaGate.Approved replicas,Runnable lease);
 }
 private final CapabilityNativeAdapter n;
 private final GatewayInventory inventory;
 private final LegacyMcpReadiness probe;
 private final RouteConvergence convergence;

 LegacyMcpPreviewRules(CapabilityNativeAdapter n,GatewayInventory inventory,LegacyMcpReadiness probe,RouteConvergence convergence){
  this.n=n;this.inventory=inventory;this.probe=java.util.Objects.requireNonNull(probe);
  this.convergence=java.util.Objects.requireNonNull(convergence);
 }

 void clean(Map<String,Object> job,String token,Runnable heartbeat){
  heartbeat.run();
  var resolver=new LegacyMcpRevision(n.catalog);
  var frozen=resolver.releaseMounts(job);var routes=frozen.routes();
  var execution=new LegacyMcpExecutionFence(n.catalog.db,job,PHASE,token,routes,LegacyMcpPreviewRules::conflict);
  Runnable lease=execution.guard(heartbeat);lease.run();
  resolver.requireSealedJob(job,routes,LegacyMcpPreviewRules::conflict);
  var replicas=n.connection.legacyMcpReplicas.requireAllowed(routes);
  var readiness=new LegacyMcpStageReadiness(n.connection.legacyMcpReplicas,routes,probe);
  var auth=new LegacyMcpAuthJournal(n);var protection=new LegacyMcpProtectionJournal(n);
  var completed=List.of(new CapabilityNativeAdapter.LegacyStageMount("publish",routes.formal(),false),
    new CapabilityNativeAdapter.LegacyStageMount("remove-preview",routes.preview(),true));
  var original=n.verifyLegacyPublicationStage(inventory,job,completed,lease);
  Runnable fence=()->{
   lease.run();
   if(!frozen.equals(resolver.releaseMounts(job))
      ||!original.equals(n.verifyLegacyPublicationStage(inventory,job,completed,lease)))throw conflict();
   lease.run();
  };
  var preAuth=auth.observePreviewCleanup(job,routes,lease);
  var preProtection=protection.observePreviewCleanup(job,routes,lease);
  var instances=verifyAbsence(job,replicas,readiness,lease);
  fence.run();
  LegacyMcpKeyAuth.requireSameObservation(preAuth,auth.observePreviewCleanup(job,routes,lease));
  if(!preProtection.equals(protection.observePreviewCleanup(job,routes,lease)))throw conflict();
  // Keep native key-auth's precise deny rule until both independent filters have removed their preview selectors.
  Runnable protectionFence=()->{
   requireSameInstances(instances,convergence.requireAbsent(replicas,lease));
   fence.run();
   LegacyMcpKeyAuth.requireSameObservation(preAuth,auth.observePreviewCleanup(job,routes,lease));
  };
  protection.advance(job,routes,LegacyMcpProtectionJournal.Phase.REMOVE_PREVIEW,lease,protectionFence);
  var cleaned=protection.verify(job,routes,LegacyMcpProtectionJournal.Phase.REMOVE_PREVIEW,lease);
  LegacyMcpKeyAuth.requireSameObservation(preAuth,auth.observePreviewCleanup(job,routes,lease));
  auth.advance(job,routes,LegacyMcpKeyAuth.Change.REMOVE_PREVIEW,lease,()->{
   requireSameInstances(instances,convergence.requireAbsent(replicas,lease));
   fence.run();
   if(!cleaned.equals(protection.verify(job,routes,LegacyMcpProtectionJournal.Phase.REMOVE_PREVIEW,lease)))throw conflict();
  });
  var finalAuth=auth.verify(job,routes,LegacyMcpKeyAuth.Change.REMOVE_PREVIEW,lease);
  requireSameInstances(instances,verifyAbsence(job,replicas,readiness,lease));
  fence.run();
  if(!cleaned.equals(protection.verify(job,routes,LegacyMcpProtectionJournal.Phase.REMOVE_PREVIEW,lease)))throw conflict();
  LegacyMcpKeyAuth.requireSameObservation(finalAuth,auth.verify(job,routes,LegacyMcpKeyAuth.Change.REMOVE_PREVIEW,lease));
  lease.run();
  execution.advance(NEXT);
 }

 private Set<String> verifyAbsence(Map<String,Object> job,LegacyMcpReplicaGate.Approved replicas,
                            LegacyMcpStageReadiness readiness,Runnable lease){
  lease.run();var instances=convergence.requireAbsent(replicas,lease);
  readiness.verifyPreviewEntryAbsent((String)n.context(job).get("probeKey"),lease);
  lease.run();return instances;
 }
 private static void requireSameInstances(Set<String> before,Set<String> after){
  if(!before.equals(after))throw new ApiException(503,"LEGACY_MCP_ROUTE_OBSERVER_REPLICA_CHANGED",
    "核验期间网关副本发生变化，暂时保留尚未清理的保护规则");
 }
 private static ApiException conflict(){
  return new ApiException(409,"LEGACY_MCP_PREVIEW_RULES_CONFLICT","清理旧版 MCP 内部入口规则时，作业或网关配置已变化。未覆盖原生配置，请核对发布状态");
 }
}
