package com.ciic.platform;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeMcpConnectionTest {
 private static final String NAME="mcp-server-tools.internal", PREFIX="/mcp-servers/tools";

 private static Map<String,Object> nativeServer(String transport,String upstream){
  return Map.of("name","tools","type","DIRECT_ROUTE","directRouteConfig",Map.of("transportType",transport,"path",upstream));
 }
 private static Map<String,Object> ingress(String transport,String rewrite,List<String> prefixes){
  return Map.of("metadata",Map.of("name",NAME,"uid","fixture-uid","resourceVersion","42","annotations",Map.of(
   "higress.io/mcp-server","true","higress.io/mcp-server-upstream-type",transport,
   "higress.io/mcp-server-upstream-transport-type",transport,"higress.io/mcp-server-enable-path-rewrite","true",
   "higress.io/mcp-server-path-rewrite-prefix",rewrite,"higress.io/mcp-server-match-rule-type","prefix",
   "higress.io/mcp-server-match-rule-value",prefixes.getFirst())),"spec",Map.of("rules",prefixes.stream().map(p->Map.of(
    "http",Map.of("paths",List.of(Map.of("pathType","Prefix","path",p))))).toList()));
 }
 private static Map<String,Object> withAnnotation(Map<String,Object> route,String key,String value){
  var edited=new HashMap<>(route);
  var meta=new HashMap<>(GatewayInventory.map(edited.get("metadata")));
  var annotations=new HashMap<>(GatewayInventory.map(meta.get("annotations")));
  if(value==null)annotations.remove(key);else annotations.put(key,value);
  meta.put("annotations",annotations);edited.put("metadata",meta);
  return edited;
 }
 private Map<String,Object> view(String transport,String upstream,Map<String,Object> physical){
  var rows=new ArrayList<Map<String,Object>>();
  MarketCapabilities.addLive(rows,"MCP",nativeServer(transport,upstream),Map.of(NAME,physical));
  var result=new LinkedHashMap<>(rows.getFirst());
  MarketCapabilities.describeNativeConnection(rows.getFirst(),result);
  result.put("supportsNativeTrial",MarketCapabilities.supportsNativeTrial(rows.getFirst()));
  return result;
 }
 @Test void legacyPublishesPublicGetAddressAndTwoEndpointInstructionsNotUpstreamOrNewProtocol(){
  var result=view("sse","/legacy/events/mcp",ingress("sse","/legacy",List.of(PREFIX,PREFIX)));
  assertEquals("MCP_HTTP_SSE",result.get("protocol"));
  assertEquals("GET",result.get("connectionMethod"));
  assertEquals(PREFIX+"/events/mcp",result.get("path"));
  assertFalse(CapabilityModels.encode(result).contains("/legacy/"));
  assertTrue(result.get("connectionHint").toString().contains("POST"));
  assertFalse(result.containsKey("callGuide"));
  assertEquals(false,result.get("supportsNativeTrial"));
 }
 @Test void streamableKeepsItsNormalSingleEndpointAndTrialEligibility(){
  var result=view("streamable","/upstream",ingress("streamable","/upstream",List.of(PREFIX)));
  assertEquals("MCP_STREAMABLE_HTTP",result.get("protocol"));
  assertEquals(PREFIX,result.get("nativeMcpEntry"));
  assertTrue(result.containsKey("callGuide"));
  assertEquals(true,result.get("supportsNativeTrial"));
 }
 @Test void originalConsoleListNeedsAnExactDetailForLegacyOnly(){
  var summary=Map.<String,Object>of("name","tools","type","DIRECT_ROUTE");
  var legacy=ingress("sse","/legacy",List.of(PREFIX));
  var streamable=ingress("streamable","/upstream",List.of(PREFIX));
  assertTrue(NativeMcpConnection.needsLegacyDetail(summary,legacy,NAME));
  assertEquals(NativeMcpConnection.Kind.UNCONFIRMED,NativeMcpConnection.read(summary,legacy,NAME).kind());
  assertFalse(NativeMcpConnection.needsLegacyDetail(summary,streamable,NAME));
  assertEquals(new NativeMcpConnection(NativeMcpConnection.Kind.STREAMABLE,PREFIX),NativeMcpConnection.read(summary,streamable,NAME));
 }
 @Test void applicationRequestRequiresMatchingCurrentStreamableDetailAndPhysicalRoute(){
  var detail=nativeServer("streamable","/upstream");
  var route=ingress("streamable","/upstream",List.of(PREFIX));
  var ref=new MarketCapabilities.NativeReference("fixture-cap","mcp-servers","tools",NAME,"fixture-uid","MCP","Tools","PLATFORM");
  assertDoesNotThrow(()->NativeCapabilityRequests.requireStreamableMcp(ref,detail,List.of(route)));
  for(var routes:List.of(List.<Map<String,Object>>of(),List.of(route,route),List.of(ingress("sse","/upstream",List.of(PREFIX))),
      List.of(ingress("streamable","/upstream",List.of(PREFIX,"/mcp-servers/other")))))
   assertEquals("NATIVE_CAPABILITY_UNSUPPORTED",assertThrows(ApiException.class,()->NativeCapabilityRequests.requireStreamableMcp(ref,detail,routes)).code);
  assertThrows(ApiException.class,()->NativeCapabilityRequests.requireStreamableMcp(ref,nativeServer("sse","/upstream/sse"),List.of(route)));
  assertFalse(NativeMcpConnection.streamableIngress(route,NAME,"different-uid"));
  assertFalse(NativeMcpConnection.streamableIngress(route,"mcp-server-other.internal","fixture-uid"));
 }

 @Test void existingGrantCanBeRevokedAfterInPlaceTransportChangeButCannotBeAdded() throws Exception{
  // Use a real connection descriptor; the inventory itself never writes a resource.
  var adapter=new CapabilityNativeAdapter(null,new NativeCaptureConfiguration(false,""),false,"","");
  var inventory=org.mockito.Mockito.mock(GatewayInventory.class);
  org.mockito.Mockito.when(inventory.list(adapter.connection.ingress().replaceAll("/$",""))).thenReturn(List.of(ingress("sse","/upstream",List.of(PREFIX))));
  var gate=new NativeExistingGrant(adapter,inventory);var target=Map.of(NAME,"fixture-uid");
  assertDoesNotThrow(()->gate.validateTargets(target,false));
  assertEquals("NATIVE_CAPABILITY_UNSUPPORTED",assertThrows(ApiException.class,()->gate.validateTargets(target,true)).code);
 }
 @Test void noLegacyAddressWhenServiceIdentityOrResourceGenerationChangesDuringDetailRead(){
  var detail=nativeServer("sse","/legacy/events/mcp");
  var legacy=ingress("sse","/legacy",List.of(PREFIX));
  assertEquals(PREFIX+"/events/mcp",NativeMcpConnection.verifiedLegacyDetail(detail,legacy,"tools",NAME,"fixture-uid","42").entry());
  assertEquals("",NativeMcpConnection.verifiedLegacyDetail(detail,legacy,"other",NAME,"fixture-uid","42").entry());
  assertEquals("",NativeMcpConnection.verifiedLegacyDetail(detail,legacy,"tools",NAME,"original-uid","42").entry());
  assertEquals("",NativeMcpConnection.verifiedLegacyDetail(detail,legacy,"tools",NAME,"fixture-uid","41").entry());
  assertEquals("",NativeMcpConnection.verifiedLegacyDetail(detail,null,"tools",NAME,"fixture-uid","42").entry());
 }
 @Test void divergentIndependentMcpMatcherDoesNotExposeTrialOrIssueApplicationAuthorization(){
  var ref=new MarketCapabilities.NativeReference("fixture-cap","mcp-servers","tools",NAME,"fixture-uid","MCP","Tools","PLATFORM");
  for(String transport:List.of("sse","streamable")){
   String upstream="sse".equals(transport)?"/legacy/events":"/legacy";
   var route=ingress(transport,"/legacy",List.of(PREFIX));
   for(var invalid:List.of(withAnnotation(route,"higress.io/mcp-server-match-rule-value",PREFIX+"-other"),
      withAnnotation(route,"higress.io/mcp-server-match-rule-value",null),
      withAnnotation(route,"higress.io/mcp-server-match-rule-type","exact"),
      withAnnotation(route,"higress.io/use-regex","true"))){
    var rendered=view(transport,upstream,invalid);
    assertEquals("MCP_UNCONFIRMED",rendered.get("protocol"));
    assertEquals("",rendered.get("path"));
    assertEquals(false,rendered.get("supportsNativeTrial"));
    assertEquals("NATIVE_CAPABILITY_UNSUPPORTED",assertThrows(ApiException.class,()->NativeCapabilityRequests.requireStreamableMcp(
      ref,nativeServer(transport,upstream),List.of(invalid))).code);
   }
  }
 }
 @Test void ambiguousMismatchedEncodedAndUnscopedPathsDoNotOfferAnAddress(){
  for(var result:List.of(
   view("streamable","/upstream",ingress("sse","/upstream",List.of(PREFIX))),
   view("sse","/legacy/event",ingress("sse","/legacy",List.of(PREFIX,"/mcp-servers/other"))),
   view("sse","/legacy-sibling/sse",ingress("sse","/legacy",List.of(PREFIX))),
   view("sse","/legacy/%2e%2e",ingress("sse","/legacy",List.of(PREFIX))),
   view("sse","/legacy/event",Map.of()))) {
   assertEquals("MCP_UNCONFIRMED",result.get("protocol"));
   assertEquals("",result.get("path"));
   assertFalse(result.containsKey("callGuide"));
   assertEquals(false,result.get("supportsNativeTrial"));
  }
 }
}
