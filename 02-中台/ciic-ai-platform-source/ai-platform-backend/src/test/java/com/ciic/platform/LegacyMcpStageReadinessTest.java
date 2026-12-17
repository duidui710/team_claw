package com.ciic.platform;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyMcpStageReadinessTest {
 private static final String A="https://gateway-1.invalid:443",B="https://gateway-2.invalid:443";
 private static final String FORMAL="/mcp-servers/example",PREVIEW="platform-probe-1234567890abcdef1234567890abcdef";
 private static final String INTERNAL="/mcp-servers/"+PREVIEW,SUFFIX="/sse",KEY="temporary-only-in-fixture",REV="fixture-revision";
 private final LegacyMcpReadiness probe=mock(LegacyMcpReadiness.class);
 private final Runnable lease=()->{};
 private LegacyMcpStageReadiness stage(){
  var gate=new LegacyMcpReplicaGate(true,"https://service.invalid","https://cluster.invalid",A+","+B,
   FORMAL+"|mcp-upstream.dns:8080|fixture.invalid|HTTP|/legacy/sse|/sse");
  var connection=new NativeGatewayConnection(NativeGatewayConnection.review("http://127.0.0.1:18874","http://127.0.0.1:18322"));
  var plan=new LegacyMcpPublication.Plan(LegacyMcpRoute.forPublication("example","/legacy/sse","/sse"),
   new LegacyMcpPublication.NativeSuffix("test-cfg",SUFFIX));
  return new LegacyMcpStageReadiness(gate,new LegacyMcpIngress(connection).routes(plan,
   new LegacyMcpIngress.Target("mcp-upstream.dns:8080","fixture.invalid",false),"capability-fixture",REV,PREVIEW),probe);
 }
 @Test void requiresEachPinnedReplicaAndNeverConfusesInternalAndFormalMounts()throws Exception{
  var count=new AtomicInteger();var stage=stage();
  stage.verifyProtected(LegacyMcpStageReadiness.Boundary.PREVIEW,KEY,REV,count::incrementAndGet);
  stage.verifyProtected(LegacyMcpStageReadiness.Boundary.FORMAL,KEY,REV,count::incrementAndGet);
  stage.verifyRetired("already-granted",KEY,REV,count::incrementAndGet);
  var ordered=inOrder(probe);
  for(String path:new String[]{INTERNAL,FORMAL})for(String origin:new String[]{A,B})
   ordered.verify(probe).verifyProtected(URI.create(origin),path,SUFFIX,KEY,REV);
  for(String origin:new String[]{A,B})ordered.verify(probe).verifyRetired(URI.create(origin),FORMAL,SUFFIX,"already-granted",REV,KEY);
  ordered.verifyNoMoreInteractions();assertEquals(12,count.get());
 }
 @Test void secondReplicaFailureClosesTheFirstWitnessAndDoesNotOpenAnotherAttempt()throws Exception{
  var first=mock(LegacyMcpReadiness.RetirementWitness.class);
  when(probe.prepareRetirement(URI.create(A),FORMAL,SUFFIX,KEY,REV)).thenReturn(first);
  when(probe.prepareRetirement(URI.create(B),FORMAL,SUFFIX,KEY,REV)).thenThrow(new IOException("private fixture details"));
  var failure=assertThrows(ApiException.class,()->stage().prepareRetirement(KEY,REV,lease));
  assertEquals("LEGACY_MCP_READINESS_PENDING",failure.code);assertNull(failure.getCause());
  verify(first).close();verifyNoMoreInteractions(first);
 }
 @Test void withdrawalIsNotProvedByOnlyTheFirstReplicaAndWitnessesNeverReopen()throws Exception{
  var first=mock(LegacyMcpReadiness.RetirementWitness.class);var second=mock(LegacyMcpReadiness.RetirementWitness.class);
  when(probe.prepareRetirement(URI.create(A),FORMAL,SUFFIX,KEY,REV)).thenReturn(first);
  when(probe.prepareRetirement(URI.create(B),FORMAL,SUFFIX,KEY,REV)).thenReturn(second);
  doThrow(new IOException()).when(second).verify();
  try(var witnesses=stage().prepareRetirement(KEY,REV,lease)){
   assertEquals("LEGACY_MCP_RETIREMENT_PENDING",assertThrows(ApiException.class,()->witnesses.verifyWithdrawal(lease)).code);
   assertThrows(IllegalStateException.class,()->witnesses.verifyWithdrawal(lease));
  }
  var ordered=inOrder(first,second);ordered.verify(first).verify();ordered.verify(second).verify();
  ordered.verify(second).close();ordered.verify(first).close();ordered.verifyNoMoreInteractions();
  verify(probe,times(2)).prepareRetirement(any(),anyString(),anyString(),anyString(),anyString());
 }
 @Test void retriesOnlyStillAcceptedTemporaryKeyOnTheOriginalWitnessWithoutReopeningAnotherStream()throws Exception{
  var first=mock(LegacyMcpReadiness.RetirementWitness.class);var second=mock(LegacyMcpReadiness.RetirementWitness.class);
  when(probe.prepareRetirement(URI.create(A),FORMAL,SUFFIX,KEY,REV)).thenReturn(first);
  when(probe.prepareRetirement(URI.create(B),FORMAL,SUFFIX,KEY,REV)).thenReturn(second);
  doThrow(new LegacyMcpReadiness.WithdrawalPending()).doNothing().when(first).verify();
  var renewals=new AtomicInteger();
  try(var witnesses=stage().prepareRetirement(KEY,REV,lease)){
   witnesses.verifyWithdrawal(renewals::incrementAndGet);
  }
  var ordered=inOrder(first,second);ordered.verify(first,times(2)).verify();ordered.verify(second).verify();
  ordered.verify(second).close();ordered.verify(first).close();ordered.verifyNoMoreInteractions();
  verify(probe,times(2)).prepareRetirement(any(),anyString(),anyString(),anyString(),anyString());
  assertEquals(5,renewals.get());
 }

 @Test void previewRemovalChecksBothReplicasAndNeverUsesTheFormalEntry()throws Exception{
  var failure=new IOException("fixture removal has not propagated");
  doThrow(failure).when(probe).verifyEntryAbsent(URI.create(B),INTERNAL,SUFFIX,KEY);
  assertEquals("LEGACY_MCP_PREVIEW_STILL_ACTIVE",
      assertThrows(ApiException.class,()->stage().verifyPreviewEntryAbsent(KEY,lease)).code);
  var ordered=inOrder(probe);
  ordered.verify(probe).verifyEntryAbsent(URI.create(A),INTERNAL,SUFFIX,KEY);
  ordered.verify(probe).verifyEntryAbsent(URI.create(B),INTERNAL,SUFFIX,KEY);
  ordered.verifyNoMoreInteractions();
 }

 @Test void losingLeaseAfterAResponseStopsBeforeContactingTheNextReplica()throws Exception{
  var count=new AtomicInteger();var lost=new ApiException(409,"LEASE_LOST","fixture lease expired");
  assertSame(lost,assertThrows(ApiException.class,()->stage().verifyProtected(LegacyMcpStageReadiness.Boundary.FORMAL,KEY,REV,()->{
   if(count.incrementAndGet()==2)throw lost;
  })));
  verify(probe).verifyProtected(URI.create(A),FORMAL,SUFFIX,KEY,REV);verifyNoMoreInteractions(probe);
 }
}
