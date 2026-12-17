package com.ciic.platform;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Read-only verification on the approved, deployment-pinned replica set. Does not write native resources. */
final class LegacyMcpStageReadiness {
 enum Boundary { PREVIEW, FORMAL }
 private final LegacyMcpReplicaGate.Approved approved;
 private final LegacyMcpReadiness probe;

 LegacyMcpStageReadiness(LegacyMcpReplicaGate gate,LegacyMcpIngress.Routes routes,LegacyMcpReadiness probe){
  approved=gate.requireAllowed(routes);this.probe=Objects.requireNonNull(probe);
 }

 void verifyProtected(Boundary boundary,String key,String revision,Runnable lease){
  var route=switch(boundary){case PREVIEW->approved.preview();case FORMAL->approved.formal();};
  verify("LEGACY_MCP_READINESS_PENDING",()->{
   for(var origin:approved.origins()){
    lease.run();probe.verifyProtected(origin,route.publicPrefix(),route.sseSuffix(),key,revision);lease.run();
   }
  });
 }

 /** The callers must hold the deletion receipt and keep the preview deny rules until this check passes. */
 void verifyPreviewEntryAbsent(String formerKey,Runnable lease){
  var route=approved.preview();
  verify("LEGACY_MCP_PREVIEW_STILL_ACTIVE",()->{
   for(var origin:approved.origins()){
    lease.run();probe.verifyEntryAbsent(origin,route.publicPrefix(),route.sseSuffix(),formerKey);lease.run();
   }
  });
 }

 /** On retry after withdrawal, verify with a credential that already has a current independent grant. */
 void verifyRetired(String grantedKey,String withdrawnKey,String revision,Runnable lease){
  var route=approved.formal();
  verify("LEGACY_MCP_RETIREMENT_PENDING",()->{
   for(var origin:approved.origins()){
    lease.run();probe.verifyRetired(origin,route.publicPrefix(),route.sseSuffix(),grantedKey,revision,withdrawnKey);lease.run();
   }
  });
 }

 /** For first release without application grants, reserve a verified stream on *each* replica before the key is removed. */
 PreparedRetirement prepareRetirement(String key,String revision,Runnable lease){
  var route=approved.formal();
  var prepared=new ArrayList<LegacyMcpReadiness.RetirementWitness>();
  boolean success=false;
  try{
   verify("LEGACY_MCP_READINESS_PENDING",()->{
    for(var origin:approved.origins()){
     lease.run();prepared.add(probe.prepareRetirement(origin,route.publicPrefix(),route.sseSuffix(),key,revision));lease.run();
    }
   });
   var witnesses=new PreparedRetirement(prepared);
   success=true;
   return witnesses;
  }finally{
   if(!success)close(prepared);
  }
 }

 static final class PreparedRetirement implements AutoCloseable {
  private final List<LegacyMcpReadiness.RetirementWitness> witnesses;
  private boolean consumed;
  private PreparedRetirement(List<LegacyMcpReadiness.RetirementWitness> witnesses){this.witnesses=List.copyOf(witnesses);}
  void verifyWithdrawal(Runnable lease){
   if(consumed)throw new IllegalStateException("Legacy MCP retirement witness is no longer available");
   try{
    verify("LEGACY_MCP_RETIREMENT_PENDING",()->{
     for(var witness:witnesses)awaitWithdrawal(witness,lease);
    });
   }finally{close();}
  }
  @Override public void close(){if(!consumed){consumed=true;LegacyMcpStageReadiness.close(witnesses);}}
 }

 /** A replica can briefly serve stale auth after the conditional PUT. Reuse the positively
  * verified stream; never open a new connection with a re-issued Key to manufacture proof. */
 static void awaitWithdrawal(LegacyMcpReadiness.RetirementWitness witness,Runnable lease) throws IOException,InterruptedException {
  for(int attempt=1;;attempt++){
   lease.run();
   try{witness.verify();}
   catch(LegacyMcpReadiness.WithdrawalPending pending){
    if(attempt==40)throw pending; // Each witness also imposes an absolute lifetime of 30 seconds.
    Thread.sleep(250);continue;
   }
   lease.run();return;
  }
 }

 private static void close(List<LegacyMcpReadiness.RetirementWitness> witnesses){
  for(var witness:witnesses.reversed())try{witness.close();}catch(IOException ignored){/* Closing an observed stream is not proof of withdrawal. */}
 }
 @FunctionalInterface private interface Check{void run()throws IOException,InterruptedException;}
 private static void verify(String failure,Check check){
  try{check.run();}
  catch(InterruptedException interrupted){
   Thread.currentThread().interrupt();throw new ApiException(503,"PROBE_INTERRUPTED","逐副本检查已中断，未确认旧版 MCP 变更");
  }catch(IOException|IllegalArgumentException rejected){
   // Do not expose error causes: a network/protocol exception may contain a private stream address.
   throw new ApiException(503,failure,"尚未在所有网关副本上确认旧版 MCP 的连接与凭据状态");
  }
 }
}
