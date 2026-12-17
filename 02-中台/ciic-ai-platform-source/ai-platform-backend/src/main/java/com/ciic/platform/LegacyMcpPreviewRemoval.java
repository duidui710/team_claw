package com.ciic.platform;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Removes only the owned internal mount after successful temporary Key retirement.
 * Neither scoped protection filter nor the preview deny rule is removed in this phase. */
final class LegacyMcpPreviewRemoval {
 static final String PHASE=LegacyMcpKeyRetirement.NEXT;
 static final String NEXT="LEGACY_CLEAN_PREVIEW_RULES";
 private final CapabilityNativeAdapter n;
 private final GatewayInventory inventory;
 private final LegacyMcpReadiness probe;

 LegacyMcpPreviewRemoval(CapabilityNativeAdapter n,GatewayInventory inventory){
  this(n,inventory,new LegacyMcpReadiness(n.connection.business,Duration.ofSeconds(4)));
 }
 LegacyMcpPreviewRemoval(CapabilityNativeAdapter n,GatewayInventory inventory,LegacyMcpReadiness probe){
  this.n=n;this.inventory=inventory;this.probe=probe;
 }

 void remove(Map<String,Object> job,String token,Runnable heartbeat){
  heartbeat.run();
  var resolver=new LegacyMcpRevision(n.catalog);
  var frozen=resolver.releaseMounts(job);
  var routes=frozen.routes();
  var fence=new LegacyMcpExecutionFence(n.catalog.db,job,PHASE,token,routes,LegacyMcpPreviewRemoval::conflict);
  Runnable lease=fence.guard(heartbeat);lease.run();
  resolver.requireSealedJob(job,routes,LegacyMcpPreviewRemoval::conflict);
  var readiness=new LegacyMcpStageReadiness(n.connection.legacyMcpReplicas,routes,probe);
  var auth=new LegacyMcpAuthJournal(n);
  var protection=new LegacyMcpProtectionJournal(n);
  var formal=new CapabilityNativeAdapter.LegacyStageMount("publish",routes.formal(),false);
  var removal=new CapabilityNativeAdapter.LegacyStageMount("remove-preview",routes.preview(),true);
  var completed=List.of(formal,removal);
  var retired=auth.verify(job,routes,LegacyMcpKeyAuth.Change.RETIRE,lease);
  var protectedScope=protection.verify(job,routes,LegacyMcpProtectionJournal.Phase.PREPARE,lease);
  n.verifyLegacyPublicationStage(inventory,job,List.of(formal),lease);
  var deleteObservation=n.observeLegacyMutationStage(inventory,job,removal,List.of(formal),lease);
  if(!frozen.equals(resolver.releaseMounts(job))
     ||!protectedScope.equals(protection.verify(job,routes,LegacyMcpProtectionJournal.Phase.PREPARE,lease)))throw conflict();
  LegacyMcpKeyAuth.requireSameObservation(retired,auth.verify(job,routes,LegacyMcpKeyAuth.Change.RETIRE,lease));
  n.legacyIngressStep(job,removal.stage(),removal.route(),true,deleteObservation,lease);
  Set<GatewayInventory.VerifiedIngress> observed=n.verifyLegacyPublicationStage(inventory,job,completed,lease);
  readiness.verifyPreviewEntryAbsent((String)n.context(job).get("probeKey"),lease);
  if(!frozen.equals(resolver.releaseMounts(job))
     ||!observed.equals(n.verifyLegacyPublicationStage(inventory,job,completed,lease))
     ||!protectedScope.equals(protection.verify(job,routes,LegacyMcpProtectionJournal.Phase.PREPARE,lease)))throw conflict();
  LegacyMcpKeyAuth.requireSameObservation(retired,auth.verify(job,routes,LegacyMcpKeyAuth.Change.RETIRE,lease));
  lease.run();
  fence.advance(NEXT);
 }

 private static ApiException conflict(){
  return new ApiException(409,"LEGACY_MCP_PREVIEW_REMOVAL_CONFLICT","清理内部试运行入口时，发布状态或原生网关范围发生变化，未移除保护规则");
 }
}
