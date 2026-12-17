package com.ciic.platform;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Proves retirement on both original formal streams before permitting preview cleanup.
 * This phase alone cannot complete a release or enable legacy publication. */
final class LegacyMcpKeyRetirement {
 static final String PHASE="LEGACY_RETIRE_KEY";
 static final String NEXT="LEGACY_REMOVE_PREVIEW";
 private final CapabilityNativeAdapter n;
 private final GatewayInventory inventory;
 private final LegacyMcpReadiness probe;

 LegacyMcpKeyRetirement(CapabilityNativeAdapter n,GatewayInventory inventory){
  this(n,inventory,new LegacyMcpReadiness(n.connection.business,Duration.ofSeconds(4)));
 }
 LegacyMcpKeyRetirement(CapabilityNativeAdapter n,GatewayInventory inventory,LegacyMcpReadiness probe){
  this.n=n;this.inventory=inventory;this.probe=probe;
 }

 void retire(Map<String,Object> job,String token,Runnable heartbeat){
  heartbeat.run();
  var resolver=new LegacyMcpRevision(n.catalog);
  var frozen=resolver.releaseMounts(job);
  var fence=new LegacyMcpExecutionFence(n.catalog.db,job,PHASE,token,frozen.routes(),LegacyMcpKeyRetirement::conflict);
  Runnable lease=fence.guard(heartbeat);lease.run();
  resolver.requireSealedJob(job,frozen.routes(),LegacyMcpKeyRetirement::conflict);
  var readiness=new LegacyMcpStageReadiness(n.connection.legacyMcpReplicas,frozen.routes(),probe);
  var auth=new LegacyMcpAuthJournal(n);
  var protection=new LegacyMcpProtectionJournal(n);
  var mounts=List.of(new CapabilityNativeAdapter.LegacyStageMount("prepare",frozen.routes().preview(),false),
                     new CapabilityNativeAdapter.LegacyStageMount("publish",frozen.routes().formal(),false));
  auth.requireRetirementNotStarted(job);
  var scope=observe(job,mounts,frozen.routes(),protection,lease);
  var before=auth.verify(job,frozen.routes(),LegacyMcpKeyAuth.Change.SWITCH,lease);
  var key=(String)n.context(job).get("probeKey");
  try(var witnesses=readiness.prepareRetirement(key,job.get("revision_id").toString(),lease)){
   // Verify the same native objects after opening the streams, before revoking their Key.
   if(!frozen.equals(resolver.releaseMounts(job))||!scope.equals(observe(job,mounts,frozen.routes(),protection,lease)))throw conflict();
   LegacyMcpKeyAuth.requireSameObservation(before,auth.verify(job,frozen.routes(),LegacyMcpKeyAuth.Change.SWITCH,lease));
   auth.advance(job,frozen.routes(),LegacyMcpKeyAuth.Change.RETIRE,lease);
   var retired=auth.verify(job,frozen.routes(),LegacyMcpKeyAuth.Change.RETIRE,lease);
   witnesses.verifyWithdrawal(lease);
   if(!frozen.equals(resolver.releaseMounts(job))||!scope.equals(observe(job,mounts,frozen.routes(),protection,lease)))throw conflict();
   LegacyMcpKeyAuth.requireSameObservation(retired,auth.verify(job,frozen.routes(),LegacyMcpKeyAuth.Change.RETIRE,lease));
   lease.run();
   fence.advance(NEXT);
  }
 }

 private record Observation(Set<GatewayInventory.VerifiedIngress> routes,List<LegacyMcpProtectionJournal.Observation> protection){}
 private Observation observe(Map<String,Object> job,List<CapabilityNativeAdapter.LegacyStageMount> mounts,
     LegacyMcpIngress.Routes routes,LegacyMcpProtectionJournal protection,Runnable lease){
  return new Observation(n.verifyLegacyPublicationStage(inventory,job,mounts,lease),
    protection.verify(job,routes,LegacyMcpProtectionJournal.Phase.PREPARE,lease));
 }
 private static ApiException conflict(){
  return new ApiException(409,"LEGACY_MCP_RETIREMENT_CONFLICT","撤销临时 Key 时，发布状态或原生网关范围发生变化，未确认发布");
 }
}
