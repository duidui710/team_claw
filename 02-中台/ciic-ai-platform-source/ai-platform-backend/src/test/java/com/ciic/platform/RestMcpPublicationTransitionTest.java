package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static com.ciic.platform.CapabilityModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RestMcpPublicationTransitionTest {
 private static final RestMcp LEGACY=new RestMcp("lookup","Lookup",List.of());
 private static final RestMcp PER_TOOL=new RestMcp(null,null,null,List.of(
   new RestMcpTool("lookup","Lookup","/lookup",List.of()),new RestMcpTool("estimate","Estimate","/estimate",List.of())));
 private static Snapshot snapshot(String id,String path,RestMcp config){
  var iface=new Interface(id,"entry",path,CapturePlans.Protocol.MCP_STREAMABLE_HTTP,"upstream",
     McpRestNative.perToolPaths(config)?null:"/lookup",McpRestNative.probeDefinition(),
     null,null,null,null,null,null,null,null,null,null,null,null,null,config);
  return new Snapshot(List.of(iface));
 }
 @Test void sameEntranceCannotSwitchFromLegacyToPerToolOrRestoreLegacyInReverse(){
  var legacy=snapshot("iface","/mcp",LEGACY);var multi=snapshot("iface","/mcp",PER_TOOL);
  for(var pair:List.of(List.of(legacy,multi),List.of(multi,legacy),List.of(snapshot("iface","/mcp",null),multi),
    List.of(multi,snapshot("replacement","/mcp",LEGACY)),List.of(legacy,snapshot("iface","/new",PER_TOOL)))){
   var error=assertThrows(ApiException.class,()->McpRestNative.requireSafeSequentialPublication(pair.getFirst(),pair.getLast()));
   assertEquals("REST_MCP_TRANSITION_BLOCKED",error.code);
  }
 }
 @Test void gateDoesNotClaimFirstPublicationSameModeOrIndependentEntrancesHaveBeenVerified(){
  var multi=snapshot("iface","/mcp",PER_TOOL);var legacy=snapshot("other","/legacy",LEGACY);
  for(var pair:List.of(List.of(new Snapshot(List.of()),multi),List.of(multi,multi),List.of(legacy,legacy),
    List.of(legacy,multi),List.of(multi,new Snapshot(List.of()))))
   assertDoesNotThrow(()->McpRestNative.requireSafeSequentialPublication(pair.getFirst(),pair.getLast()));
 }
 @Test void marketWorkerNeverUsesSharedFormatterForDifferentToolUpstreams(){
  var db=mock(JdbcTemplate.class);
  var catalog=new CapabilityCatalog(db,null,null,mock(PlatformTransactionManager.class));
  var adapter=spy(new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),false,"",""));
  doNothing().when(adapter).bindTarget();
  var independent=new RestMcp(null,null,null,List.of(new RestMcpTool("lookup","Look up","/lookup",List.of(),"another-source")));
  String read="SELECT snapshot_json FROM capability_revision WHERE id=?";
  when(db.queryForObject(read,String.class,"next")).thenReturn(encode(snapshot("iface","/mcp",independent)));
  var job=new HashMap<String,Object>(Map.of("id","operation","capability_id","cap","kind","RELEASE",
    "phase","PREPARE","revision_id","next"));
  assertEquals(McpRestNative.MULTI_SOURCE_UNVERIFIED,assertThrows(ApiException.class,()->adapter.execute(job,()->fail("publication began"))).code);
  verify(db).queryForObject(read,String.class,"next");
  verifyNoMoreInteractions(db);
  verify(adapter,never()).request(any(),any(),any());
  assertEquals("PREPARE",job.get("phase"));
 }
 @Test void marketWorkerRejectsUnsafePublicationBeforeItReadsOrWritesNativeResources(){
  var db=mock(JdbcTemplate.class);
  var catalog=new CapabilityCatalog(db,null,null,mock(PlatformTransactionManager.class));
  var adapter=spy(new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),false,"",""));
  doNothing().when(adapter).bindTarget();
  String read="SELECT snapshot_json FROM capability_revision WHERE id=?";
  when(db.queryForObject(read,String.class,"next")).thenReturn(encode(snapshot("iface","/mcp",PER_TOOL)));
  when(db.queryForObject(read,String.class,"current")).thenReturn(encode(snapshot("iface","/mcp",LEGACY)));
  var job=new HashMap<String,Object>(Map.of("id","operation","capability_id","cap","kind","RELEASE",
    "phase","PREPARE","revision_id","next","previous_revision_id","current"));
  assertEquals("REST_MCP_TRANSITION_BLOCKED",assertThrows(ApiException.class,()->adapter.execute(job,()->fail("publication began"))).code);
  verify(db).queryForObject(read,String.class,"next");
  verify(db).queryForObject(read,String.class,"current");
  verifyNoMoreInteractions(db);
  verify(adapter,never()).request(any(),any(),any());
  assertEquals("PREPARE",job.get("phase"));
 }
}
