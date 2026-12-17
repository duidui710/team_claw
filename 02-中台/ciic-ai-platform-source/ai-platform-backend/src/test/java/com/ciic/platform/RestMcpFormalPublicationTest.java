package com.ciic.platform;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static com.ciic.platform.CapabilityModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RestMcpFormalPublicationTest {
 private static final String DESTINATION="service.dns:80", PREVIEW="platform-mcprest-probe.dns:9";
 private static final Map<String,Object> JOB=Map.of("id","release-"+"a".repeat(32),"kind","RELEASE","revision_id","rev");
 private static final Interface IFACE=new Interface("iface-"+"b".repeat(32),"tools","/tools",
  CapturePlans.Protocol.MCP_STREAMABLE_HTTP,"source",null,McpRestNative.probeDefinition(),
  null,null,null,null,null,null,null,null,null,null,null,null,null,new RestMcp(null,null,null,
  List.of(new RestMcpTool("estimate","Estimate","/estimate",List.of()))));
 private static final Interface SINGLE=new Interface(IFACE.interfaceId(),"tools","/tools",
  CapturePlans.Protocol.MCP_STREAMABLE_HTTP,"source","/lookup",McpRestNative.probeDefinition(),
  null,null,null,null,null,null,null,null,null,null,null,null,null,new RestMcp("lookup","Lookup",List.of(),null));
 private static CapabilityNativeAdapter adapter(){
  return new CapabilityNativeAdapter(new CapabilityCatalog(mock(JdbcTemplate.class),new KeyVault("ab".repeat(32),"cd".repeat(32)),null,
    mock(PlatformTransactionManager.class)),new NativeCaptureConfiguration(false,""),false,"","");
 }
 private static Map<String,Object> route(){
  return Map.of("kind","Ingress","metadata",Map.of("annotations",Map.of(RestMcpTransitionRoute.ENABLE,"false",
   CallGuidePublication.RESPONSE_HEADER,"X-Platform-Revision rev","higress.io/destination",DESTINATION)));
 }
 private static void sealedIntent(CapabilityNativeAdapter n,Map<String,Object> projection,String state){
  var name=n.stable(IFACE);var key="stable:"+IFACE.interfaceId();var id=JOB.get("id");
  var meta=new LinkedHashMap<>(GatewayInventory.map(projection.get("metadata")));meta.put("name",name);
  var intent=Map.of("metadata",meta);
  var encrypted=n.catalog.vault.encrypt(encode(intent),id+":"+key);
  when(n.catalog.db.queryForList(contains("encrypted_market_intent"),eq(id),eq(key)))
   .thenReturn(List.of(Map.of("resource_path",n.ingress+name,"state",state,"encrypted_market_intent",encrypted,"encrypted_target",encrypted)));
 }
 private static String header(Map<String,Object> route){
  return (String)GatewayInventory.map(GatewayInventory.map(route.get("metadata")).get("annotations"))
   .get(CallGuidePublication.RESPONSE_HEADER);
 }
 @Test void releaseRoutesAndPrivateChallengeUseTheSameDistinctMarkers(){
  var n=spy(adapter());var gate=new RestMcpFormalPublication(n);
  var dry=route();assertSame(dry,gate.markRoute(JOB,IFACE,false,dry));
  n.restMcpFormalObserver=mock(RestMcpFormalObserver.class);
  when(n.restMcpFormalObserver.enabled()).thenReturn(true);
  var formal=header(gate.markRoute(JOB,IFACE,false,dry));
  var hidden=header(gate.markRoute(JOB,IFACE,true,dry));
  var prefix="X-Platform-Revision rev\n"+RestMcpRouteWitness.HEADER+" ";
  assertTrue(formal.startsWith(prefix));assertTrue(hidden.startsWith(prefix));assertNotEquals(formal,hidden);
  assertEquals(formal,header(gate.markRoute(JOB,IFACE,false,dry)));
  var grant=new LinkedHashMap<>(JOB);grant.put("kind","GRANT");
  assertSame(dry,gate.markRoute(grant,IFACE,false,dry));
  assertEquals("X-Platform-Revision rev",header(dry));
  var mounts=Map.of(n.stable(IFACE),new RestMcpFormalObserver.Mount(IFACE.path(),formal.substring(prefix.length()),null,DESTINATION),
    n.hidden(JOB,IFACE),new RestMcpFormalObserver.Mount(n.hiddenPath(JOB,IFACE),hidden.substring(prefix.length()),null,PREVIEW));
  sealedIntent(n,gate.markRoute(JOB,IFACE,false,dry),"APPLIED");
  var formatter=new McpRestNative(n);
  Runnable lease=()->{};
  try(var source=mockStatic(GatewaySourceRuntime.class)){
   source.when(()->GatewaySourceRuntime.upstream(n,"source")).thenReturn(Map.of("scheme","HTTP","host","synthetic.invalid","port",8080));
   var digest=RestMcpFormalObserver.formatterDigest(formatter.config(JOB,IFACE));
   assertEquals(List.of(n.stable(IFACE)),formatter.formalRoutes(JOB,IFACE));
   gate.verify(JOB,IFACE,lease);
   verify(n.restMcpFormalObserver).verify(formatter.name(IFACE,"formal",JOB),Map.of(n.stable(IFACE),mounts.get(n.stable(IFACE))),digest,lease);
   String legacyStep=n.legacyPreviewStep(IFACE);
   doReturn(true).when(n).hasLegacyPublicationPreview(JOB);
   doReturn(true).when(n).hasPublicationStep(JOB,legacyStep);
   gate.verify(JOB,IFACE,lease);
   verify(n.restMcpFormalObserver).verify(formatter.name(IFACE,"formal",JOB),mounts,digest,lease);
   when(n.restMcpFormalObserver.verify(formatter.name(IFACE,"formal",JOB),mounts,digest,lease))
    .thenThrow(RestMcpFormalObserver.pending());
   assertEquals("REST_MCP_FORMAL_OBSERVER_PENDING",assertThrows(ApiException.class,()->gate.verify(JOB,IFACE,lease)).code);
   // Once preview is gone, a retry must ask for a new receipt with only the formal mount.
   var formalOnly=Map.of(n.stable(IFACE),mounts.get(n.stable(IFACE)));
   var cleanup=new LinkedHashMap<>(JOB);cleanup.put("phase","CLEANUP");
   doReturn(true).when(n).hasLegacyPublicationPreview(cleanup);
   doReturn(true).when(n).hasPublicationStep(cleanup,legacyStep);
   String step=McpRestNative.FORMAL_CLEANUP+IFACE.key(),path=n.wasm+formatter.name(IFACE,"formal",JOB);
   doNothing().when(n).step(eq(cleanup),eq(step),eq(path),any(),eq(false),same(lease));
   gate.verifyAfterPreviewRetired(cleanup,IFACE,lease);
   var order=inOrder(n,n.restMcpFormalObserver);
   order.verify(n).step(eq(cleanup),eq(step),eq(path),any(),eq(false),same(lease));
   order.verify(n.restMcpFormalObserver).verify(formatter.name(IFACE,"formal",JOB),formalOnly,digest,lease);
   when(n.restMcpFormalObserver.verify(formatter.name(IFACE,"formal",JOB),formalOnly,digest,lease))
    .thenThrow(RestMcpFormalObserver.pending());
   assertEquals("REST_MCP_FORMAL_OBSERVER_PENDING",assertThrows(ApiException.class,()->gate.verifyAfterPreviewRetired(cleanup,IFACE,lease)).code);
   doThrow(new ApiException(409,"NATIVE_DRIFT","fixture")).when(n).step(eq(cleanup),eq(step),eq(path),any(),eq(false),same(lease));
   assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->gate.verifyAfterPreviewRetired(cleanup,IFACE,lease)).code);
   verify(n.restMcpFormalObserver,times(3)).verify(formatter.name(IFACE,"formal",JOB),formalOnly,digest,lease);
  }
 }
 @Test void cannotOptOutOnRetryOrTrustAnUnappliedOrMissingFormalIntent(){
  var n=adapter();var gate=new RestMcpFormalPublication(n);
  var observer=mock(RestMcpFormalObserver.class);n.restMcpFormalObserver=observer;
  when(observer.enabled()).thenReturn(true);
  var marked=gate.markRoute(JOB,IFACE,false,route());
  Runnable lease=()->{};
  assertEquals("REST_MCP_FORMAL_OBSERVER_INVALID",assertThrows(ApiException.class,()->gate.verify(JOB,IFACE,lease)).code);
  sealedIntent(n,marked,"PLANNED");
  assertEquals("REST_MCP_FORMAL_OBSERVER_INVALID",assertThrows(ApiException.class,()->gate.verify(JOB,IFACE,lease)).code);
  sealedIntent(n,marked,"APPLIED");
  when(observer.enabled()).thenReturn(false);
  assertEquals("REST_MCP_FORMAL_OBSERVER_UNCONFIGURED",assertThrows(ApiException.class,()->gate.verify(JOB,IFACE,lease)).code);
  assertEquals("REST_MCP_FORMAL_OBSERVER_UNCONFIGURED",
   assertThrows(ApiException.class,()->gate.verifyAfterPreviewRetired(JOB,IFACE,lease)).code);
  sealedIntent(n,route(),"APPLIED");
  assertDoesNotThrow(()->gate.verifyAfterPreviewRetired(JOB,IFACE,lease));
  verify(observer,never()).verify(any(),any(),any(),any());
 }
 @Test void singleToolReleaseAndCleanupAttestTheExactUpstreamRewrite(){
  var n=spy(adapter());var gate=new RestMcpFormalPublication(n);
  n.restMcpFormalObserver=mock(RestMcpFormalObserver.class);
  when(n.restMcpFormalObserver.enabled()).thenReturn(true);
  var single=Map.<String,Object>of("kind","Ingress","metadata",Map.of("annotations",Map.of(
   RestMcpTransitionRoute.ENABLE,"true",RestMcpTransitionRoute.PATH,"/lookup",
   CallGuidePublication.RESPONSE_HEADER,"X-Platform-Revision rev","higress.io/destination",DESTINATION)));
  var formal=gate.markRoute(JOB,SINGLE,false,single);
  var preview=gate.markRoute(JOB,SINGLE,true,single);
  var rewrite=GatewayInventory.map(GatewayInventory.map(formal.get("metadata")).get("annotations"));
  assertEquals("true",rewrite.get(RestMcpTransitionRoute.ENABLE));
  assertEquals("/lookup",rewrite.get(RestMcpTransitionRoute.PATH));
  assertThrows(ApiException.class,()->gate.markRoute(JOB,SINGLE,false,route()));
  sealedIntent(n,formal,"APPLIED");
  var name=n.stable(SINGLE);var hidden=n.hidden(JOB,SINGLE);
  var mounts=Map.of(name,new RestMcpFormalObserver.Mount(SINGLE.path(),stage(formal),"/lookup",DESTINATION),
   hidden,new RestMcpFormalObserver.Mount(n.hiddenPath(JOB,SINGLE),stage(preview),"/lookup",PREVIEW));
  var formatter=new McpRestNative(n);
  Runnable lease=()->{};
  try(var source=mockStatic(GatewaySourceRuntime.class)){
   source.when(()->GatewaySourceRuntime.upstream(n,"source")).thenReturn(Map.of("scheme","HTTP","host","synthetic.invalid","port",8080));
   var digest=RestMcpFormalObserver.formatterDigest(formatter.config(JOB,SINGLE));
   var plugin=formatter.name(SINGLE,"formal",JOB);
   when(n.catalog.db.queryForObject(contains("SELECT EXISTS"),eq(Integer.class),eq(JOB.get("id")),anyString())).thenReturn(1);
   gate.verify(JOB,SINGLE,lease);
   verify(n.restMcpFormalObserver).verify(plugin,mounts,digest,lease);
   var cleanup=new LinkedHashMap<>(JOB);cleanup.put("phase","CLEANUP");
   doNothing().when(n).step(eq(cleanup),eq(McpRestNative.FORMAL_CLEANUP+SINGLE.key()),eq(n.wasm+plugin),any(),eq(false),same(lease));
   gate.verifyAfterPreviewRetired(cleanup,SINGLE,lease);
   verify(n.restMcpFormalObserver).verify(plugin,Map.of(name,mounts.get(name)),digest,lease);
   when(n.restMcpFormalObserver.enabled()).thenReturn(false);
   assertEquals("REST_MCP_FORMAL_OBSERVER_UNCONFIGURED",assertThrows(ApiException.class,()->gate.verify(cleanup,SINGLE,lease)).code);
  }
 }
 @Test void formalWorkerUsesReadOnlyReceiptInsteadOfSendingATemporaryKeyToBusinessIngress(){
  var n=spy(adapter());var gate=new RestMcpFormalPublication(n);
  var observer=mock(RestMcpFormalObserver.class);n.restMcpFormalObserver=observer;
  when(observer.enabled()).thenReturn(true);
  sealedIntent(n,gate.markRoute(JOB,IFACE,false,route()),"APPLIED");
  when(n.catalog.db.queryForObject(contains("ai_provider IS NOT NULL"),eq(Integer.class),eq(IFACE.upstreamId()))).thenReturn(0);
  doReturn(401).when(n).probe(JOB,IFACE,false,null,false);
  doThrow(new AssertionError("must not probe the business ingress with a credential"))
   .when(n).probe(eq(JOB),eq(IFACE),eq(false),isNotNull(),anyBoolean());
  Runnable lease=()->{};
  try(var source=mockStatic(GatewaySourceRuntime.class)){
   source.when(()->GatewaySourceRuntime.upstream(n,"source")).thenReturn(Map.of("scheme","HTTP","host","synthetic.invalid","port",8080));
   var verified=List.of("a".repeat(64),"b".repeat(64));
   when(observer.verify(any(),any(),any(),same(lease))).thenReturn(verified);
   n.verifyFormalInterface(JOB,IFACE,lease,null);
   var order=inOrder(observer,n);
   order.verify(observer).verify(any(),any(),any(),same(lease));
   order.verify(n).probe(JOB,IFACE,false,null,false);
   doReturn(404).when(n).probe(JOB,IFACE,false,null,false);
   assertEquals("AUTH_NOT_EFFECTIVE",assertThrows(ApiException.class,
    ()->n.verifyFormalInterface(JOB,IFACE,lease,null)).code);
   when(observer.verify(any(),any(),any(),same(lease))).thenThrow(RestMcpFormalObserver.pending());
   clearInvocations(n);
   assertEquals("REST_MCP_FORMAL_OBSERVER_PENDING",assertThrows(ApiException.class,
    ()->n.verifyFormalInterface(JOB,IFACE,lease,null)).code);
   verify(n,never()).probe(any(),any(),anyBoolean(),nullable(String.class),anyBoolean());
  }
 }
 private static String stage(Map<String,Object> route){
  return header(route).lines().reduce((first,last)->last).orElseThrow().substring(RestMcpRouteWitness.HEADER.length()+1);
 }
 @Test void digestAndChallengeRejectReplayPartialAndMismatchedEvidence(){
  var tool=Map.of("name","估价🧪\n\u001f","enabled",true,"tags",List.of("x:",false));
  var digest=RestMcpFormalObserver.formatterDigest(Map.of("tools",List.of(tool),"server",Map.of("name","r")));
  assertEquals("292765fe40eaab0b7725a44a2d8882babfcbb435e375f847097183e471bc45fe",digest);
  var mount=Map.of("platform-route-entry",new RestMcpFormalObserver.Mount("/tools","a".repeat(32)));
  var req=RestMcpFormalObserver.challenge("local","higress-boundary","platform-mcprest-"+"b".repeat(32),mount,digest,"c".repeat(64),123L);
  var body=new LinkedHashMap<>(req);
  body.put("replicas",List.of("1".repeat(64),"2".repeat(64)));
  var json=LegacyMcpObserverTransport.JSON;
  assertEquals(body.get("replicas"),RestMcpFormalObserver.validateReceipt(req,json.writeValueAsBytes(body)));
  for(var epochs:List.of(List.of("1".repeat(64)),List.of("1".repeat(64),"1".repeat(64)))){
   body.put("replicas",epochs);
   assertThrows(ApiException.class,()->RestMcpFormalObserver.validateReceipt(req,json.writeValueAsBytes(body)));
  }
  body.put("replicas",List.of("1".repeat(64),"2".repeat(64)));
  for(String field:List.of("nonce","configDigest")){
   body.put(field,"4".repeat(64));
   assertThrows(ApiException.class,()->RestMcpFormalObserver.validateReceipt(req,json.writeValueAsBytes(body)));
   body.put(field,req.get(field));
  }
 }
 @Test void fixedRouteRewriteIsBoundToTheSameReceiptAsTheFormatter(){
  var digest="d".repeat(64);var nonce="c".repeat(64);var marker="b".repeat(32);
  var plugin="platform-mcprest-"+"a".repeat(32);var formal="platform-route-entry";
  var mount=new RestMcpFormalObserver.Mount("/tools",marker,"/lookup",DESTINATION);
  var req=RestMcpFormalObserver.challenge("local","higress-boundary",plugin,Map.of(formal,mount),digest,nonce,123L);
  var wire=List.of("/tools",marker,"19db1cb2f0fcb9f4919fc7acb3228e5b6ba460436181d85167109ce0a3b0f0e0",
   "2237f1e2d97a6763514f9b1ef499b38b5b8f3066f7e103c5e2e9dc1d827e73e6");
  assertEquals(2,req.get("version"));
  assertFalse(req.toString().contains(DESTINATION));
  assertEquals(Map.of(formal,wire),req.get("mounts"));
  assertThrows(ApiException.class,()->new RestMcpFormalObserver.Mount("/tools",marker,"/../lookup"));
  var body=new LinkedHashMap<>(req);body.put("replicas",List.of("1".repeat(64),"2".repeat(64)));
  var json=LegacyMcpObserverTransport.JSON;
  assertEquals(body.get("replicas"),RestMcpFormalObserver.validateReceipt(req,json.writeValueAsBytes(body)));
  for(var incorrect:List.of(List.of("/tools",marker),List.of("/tools",marker,"f".repeat(64)),List.of("/tools",marker,wire.get(2),"f".repeat(64)))){
   body.put("mounts",Map.of(formal,incorrect));
   assertThrows(ApiException.class,()->RestMcpFormalObserver.validateReceipt(req,json.writeValueAsBytes(body)));
  }
 }
}
