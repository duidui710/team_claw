package com.ciic.platform;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class GatewayResourceDirectoryTest {
 @Test void logicalMcpDirectoryShowsPublicEntryNotRemoteToolPath(){var raw=Map.<String,Object>of("name","mcp-example","publicPath","/platform/tools","directRouteConfig",Map.of("path","/remote/mcp"),"services",List.of(Map.of("name","shared-source.dns")));var row=GatewayResourceDirectory.route("MCP",raw);assertEquals("/platform/tools",GatewayInventory.map(((List<?>)row.get("paths")).getFirst()).get("path"));assertEquals("mcp-servers",row.get("kind"));}
 @Test void aiIsOneLogicalRouteAndHasProviderTargets(){var raw=Map.<String,Object>of("name","chat","pathPredicate",Map.of("matchValue","/v1/chat/completions"),"upstreams",List.of(Map.of("provider","shared-model")));var row=GatewayResourceDirectory.route("MODEL",raw);assertEquals("chat",row.get("name"));assertEquals("shared-model",row.get("destination"));assertTrue(GatewayResourceDirectory.internal("ai-route-chat.fallback.internal"));assertFalse(GatewayResourceDirectory.internal("chat"));assertTrue(GatewayResourceDirectory.internal("platform-route-ai-load-abc"));assertTrue(GatewayResourceDirectory.internal("platform-route-ai-abc"));}
 @Test void sourcePortReconciliationOnlyUpdatesTheExactOldPort(){var spec=Map.of("defaultConfig",Map.of("cluster","outbound|18871||platform-ai-example.dns","token","preserved"),"matchRules",List.of(Map.of("config",Map.of("cluster","outbound|18870||platform-ai-example.dns"))));var replaced=(Map<?,?>)ConsoleSourceRetarget.replaceClusters(spec,"platform-ai-example","dns",18871,18992);assertEquals("outbound|18992||platform-ai-example.dns",((Map<?,?>)replaced.get("defaultConfig")).get("cluster"));assertEquals("preserved",((Map<?,?>)replaced.get("defaultConfig")).get("token"));assertTrue(CapabilityModels.encode(replaced).contains("outbound|18992||platform-ai-example.dns"));assertTrue(CapabilityModels.encode(replaced).contains("outbound|18870||platform-ai-example.dns"));}

 @Test void platformRuntimeAndDerivedProviderSourcesCannotBeRegisteredAsBusinessServices(){assertTrue(GatewayResourceDirectory.internalSource("llm-MaaS.internal"));assertTrue(GatewayResourceDirectory.internalSource("platform-governance-redis"));assertFalse(GatewayResourceDirectory.internalSource("MaaS"));assertFalse(GatewayResourceDirectory.internalSource("platform-upstream-abc"));}
 @Test void revisionScopedModelAndMcpConnectionsAreInternal(){
  assertTrue(GatewayResourceDirectory.internalSource(AiCallDeployment.service("revision","interface","primary")));
  assertTrue(GatewayResourceDirectory.internalSource(McpRestNative.PROBE_REGISTRY));
  assertFalse(GatewayResourceDirectory.internalSource("platform-ai-business"));
 }
 @Test void discoveredServicesRespectRegistryOwnershipAndRejectAmbiguousOrIncompatiblePorts(){
  var selected=Map.<String,Object>of("name","registry-a","type","nacos2");
  var rows=List.of(
   discovered("selected.nacos","registry-a","nacos2",8080,"HTTP"),
   discovered("wrong-registry.nacos","registry-b","nacos2",8080,"HTTP"),
   discovered("wrong-version.nacos","registry-a","nacos",8080,"HTTP"),
   discovered("ambiguous.nacos","registry-a","nacos2",8080,"HTTP"),
   discovered("ambiguous.nacos","registry-b","nacos2",8080,"HTTP"),
   discovered("dubbo.nacos","registry-a","nacos2",20880,"DUBBO")
  );
  assertEquals(List.of(Map.of("name","selected.nacos","port",8080,"protocol","HTTP","discoveryType","nacos2")),GatewayDiscoveredServices.externalRows(rows,selected));
 }
 @Test void nativeMarketDirectoryOnlyReturnsCurrentSourcesAndRedactsRegistryInternals(){
  var dns=Map.<String,Object>of("name","public-origin","type","dns","authSecretName","private-reference");
  var registry=Map.<String,Object>of("name","registry-a","type","nacos2");
  var active=new LinkedHashMap<>(discovered("public-origin.dns","public-origin","dns",443,"HTTPS"));
  active.put("defaultAddress","not-for-display");
  var rows=GatewayDiscoveredServices.registryRows(List.of(active,
     discovered("approved-registry.nacos","registry-a","nacos2",8080,"HTTP"),
     discovered("other-origin.dns","missing-source","dns",443,"HTTPS"),
     discovered("stale-registry.consul","registry-a","consul",8080,"HTTP"),
     discovered("protected.internal","registry-a","nacos2",8080,"HTTP")),List.of(dns,registry),true);
  assertEquals(List.of(
     Map.of("name","approved-registry.nacos","sourceName","registry-a","discoveryType","nacos2","port",8080,"protocol","HTTP"),
     Map.of("name","public-origin.dns","sourceName","public-origin","discoveryType","dns","port",443,"protocol","HTTPS")),rows);
 }
 @Test void duplicatesAcrossNativeAndRegistryDirectoriesAreNotGuessed(){
  var retained=Map.<String,Object>of("name","another.svc.cluster.local","port",80);
  assertEquals(List.of(retained),GatewayDiscoveredServices.combine(
     List.of(retained,Map.of("name","same.svc.cluster.local","port",80)),
     List.of(Map.of("name","SAME.svc.cluster.local","port",80))));
 }
 @Test void sourceSelectionRequiresAnExactObservedEntryAndDoesNotAdoptOldNames(){
  var live=new GatewaySourceRuntime.Selection("target","uid",Map.of("shared.origin","current"),".test.svc.cluster.local");
  var link=new HashMap<String,Object>(Map.of("source_name","shared.origin","native_target_digest","target","native_parent_uid","uid",
    "native_entry_scope",NativeRegistryLink.SCOPE,"native_entry_version","current"));
  assertEquals(NativeRegistryLink.State.MATCHED,live.state(link));
  link.put("native_entry_version","before");assertEquals(NativeRegistryLink.State.CHANGED,live.state(link));
  link.put("native_parent_uid","former-parent");assertEquals(NativeRegistryLink.State.RECREATED,live.state(link));
  link.put("native_target_digest","different-target");assertEquals(NativeRegistryLink.State.TARGET_CHANGED,live.state(link));
  link.remove("native_target_digest");assertEquals(NativeRegistryLink.State.UNVERIFIED,live.state(link));
  link.put("native_target_digest","target");link.put("native_parent_uid","uid");link.put("source_name","missing");
  assertEquals(NativeRegistryLink.State.MISSING,live.state(link));
 }
 private static Map<String,Object> discovered(String host,String registry,String type,int port,String protocol){
  return Map.of("hostname",host,"Attributes",Map.of("Namespace","mcp","Labels",Map.of("higress-registry-type",type,"higress-registry-name",registry)),
   "ports",List.of(Map.of("port",port,"protocol",protocol)),"endpoints",List.of("entry-not-exposed"));
 }
 @Test void aReplacementCannotBorrowAPreviousPublicationLinkInAnyDirectoryType(){
  for(String type:List.of("HTTP","MODEL","MCP")){
   var raw=Map.<String,Object>of("name","platform-route-existing","platformManaged",true,
       "platformConfiguration",Map.of("capabilityId","previous","interfaceId","orders"),
       ConsoleBusinessView.FIELD,ConsoleBusinessView.unverified());
   var row=GatewayResourceDirectory.route(type,raw);
   assertEquals(true,row.get("managed"));assertEquals("UNVERIFIED",row.get("ownershipState"));
   assertEquals("Ingress",row.get("nativeKind"));assertFalse(row.containsKey("capabilityId"));
   assertFalse(row.containsKey("platformConfiguration"));
  }
 }
 @Test void aConfirmedIngressRemainsLinkedEvenWhenItsConfigurationHasChanged(){
  for(String type:List.of("HTTP","MODEL","MCP")){
   var link=Map.of("capabilityId","orders","interfaceId","list");
   var row=GatewayResourceDirectory.route(type,Map.of("name","platform-route-existing","platformManaged",true,
       "platformConfiguration",link,ConsoleBusinessView.FIELD,Map.of("status","MISMATCH")));
   assertEquals("VERIFIED",row.get("ownershipState"));assertEquals("Ingress",row.get("nativeKind"));
   assertEquals(link,row.get("platformConfiguration"));
  }
 }
 @Test void directoryReadsTypedNativeListsWithoutNameOnlyCompatibilityProjection() {
  var api=mock(NativeConsoleClient.class);
  var ops=new GatewayConsoleOperations(api,new GatewayInventory(mock(NativeGatewayConnection.class),null),null,null,null);
  var ai=mock(ConsoleAiRoutes.class);
  var mcp=mock(ConsoleMcpRoutes.class);
  var configuration=spy(new ConsoleResourceConfigurations(ops,ai,mcp,null));
  doNothing().when(configuration).admin("superadmin");
  doReturn(Map.of("data",List.of())).when(configuration).readNative("superadmin","/v1/routes");
  var raw=Map.<String,Object>of("name","same-name","platformManaged",true);
  var envelope=new NativeConsoleClient.Reply(200,Map.of("data",List.of(raw),"total",1));
  when(api.call("GET","/v1/ai/routes",null)).thenReturn(envelope);
  when(api.call("GET","/v1/mcpServer?pageNum=1&pageSize=100",null)).thenReturn(envelope);
  when(ai.published()).thenReturn(Collections.singletonMap("same-name",null));
  when(ai.project("superadmin","same-name")).thenReturn(raw);
  when(mcp.published()).thenReturn(Collections.singletonMap("same-name",null));
  when(mcp.configuration("superadmin","same-name")).thenReturn(raw);
  when(mcp.projected(raw)).thenReturn(raw);
  var items=(List<?>)new GatewayResourceDirectory(configuration,null,mock(GatewayPublicationLookup.class)).routes("superadmin","ALL").get("items");
  assertEquals(List.of("Ingress","McpServer","AiRoute","Ingress"),items.stream()
      .map(GatewayInventory::map).map(row->row.get("nativeKind")).toList());
  assertEquals(2L,items.stream().map(GatewayInventory::map).filter(r->Boolean.TRUE.equals(r.get("legacyEditorAmbiguous"))).count());
  verify(configuration).admin("superadmin");
  verify(ai,never()).read(anyString(),anyString());
  verify(mcp,never()).read(anyString(),anyString());
  verify(api).call("GET","/v1/ai/routes",null);
  verify(api).call("GET","/v1/mcpServer?pageNum=1&pageSize=100",null);
  verifyNoMoreInteractions(api);
 }
 @Test void partialDirectoryNamesUnavailableKindsWithoutDiscardingOtherResults(){
  var api=mock(NativeConsoleClient.class);
  var ops=new GatewayConsoleOperations(api,new GatewayInventory(mock(NativeGatewayConnection.class),null),null,null,null);
  var mcp=mock(ConsoleMcpRoutes.class);
  var cfg=spy(new ConsoleResourceConfigurations(ops,mock(ConsoleAiRoutes.class),mcp,null));
  doNothing().when(cfg).admin("superadmin");
  doReturn(Map.of("data",List.of(Map.of("name","order-api")))).when(cfg).readNative("superadmin","/v1/routes");
  when(api.call("GET","/v1/ai/routes",null)).thenThrow(new ApiException(503,"NATIVE_CONSOLE_UNAVAILABLE","fixture"));
  var mcpPath="/v1/mcpServer?pageNum=1&pageSize=100";
  when(api.call("GET",mcpPath,null)).thenReturn(new NativeConsoleClient.Reply(200,Map.of("data",List.of(Map.of("name","test-mcp")),"total",1)));
  var directory=new GatewayResourceDirectory(cfg,null,mock(GatewayPublicationLookup.class));
  var combined=directory.routes("superadmin","ALL");
  assertEquals(List.of("MODEL"),combined.get("unavailableTypes"));
  assertEquals(List.of("order-api","test-mcp"),((List<?>)combined.get("items")).stream().map(GatewayInventory::map).map(r->r.get("name")).toList());
  clearInvocations(api,cfg);
  var typed=directory.routes("superadmin","MCP");
  assertEquals(List.of(),typed.get("unavailableTypes"));
  assertEquals(1,((List<?>)typed.get("items")).size());
  verify(api).call("GET",mcpPath,null);verifyNoMoreInteractions(api);
  verify(cfg,never()).readNative(anyString(),anyString());
  assertEquals(503,assertThrows(ApiException.class,()->directory.routes("superadmin","MODEL")).status);
  doThrow(new ApiException(403,"FORBIDDEN","fixture")).when(cfg).admin("ordinary");
  clearInvocations(api);
  assertEquals(403,assertThrows(ApiException.class,()->directory.routes("ordinary","ALL")).status);
  verifyNoInteractions(api);
 }
 @Test void sameNameTypedRoutesRetainSeparateManagementAndVerifiedLink() {
  var nativeRow=Map.<String,Object>of("name","same-name");
  var reference=Map.of("capabilityId","market-orders","interfaceId","query");
  var marketRow=Map.<String,Object>of("name","same-name","platformManaged",true,"platformConfiguration",reference,
      ConsoleBusinessView.FIELD,Map.of("status","MATCHED"));
  for (String type:List.of("MODEL","MCP")) {
   var pair=List.of(nativeRow,marketRow);
   var rows=GatewayResourceDirectory.routeRows(List.of(),type.equals("MODEL")?pair:List.of(),type.equals("MCP")?pair:List.of());
   assertEquals(2,rows.size());
   var ingress=rows.stream().filter(r->"Ingress".equals(r.get("nativeKind"))).findFirst().orElseThrow();
   var nativeTyped=rows.stream().filter(r->!"Ingress".equals(r.get("nativeKind"))).findFirst().orElseThrow();
   assertEquals(type.equals("MODEL")?"AiRoute":"McpServer",nativeTyped.get("nativeKind"));
   assertEquals("UNLINKED",nativeTyped.get("ownershipState"));
   assertFalse(nativeTyped.containsKey("platformConfiguration"));
   assertEquals(true,nativeTyped.get("legacyEditorAmbiguous"));
   assertEquals("VERIFIED",ingress.get("ownershipState"));
   assertEquals(reference,ingress.get("platformConfiguration"));
   assertFalse(ingress.containsKey("legacyEditorAmbiguous"));
  }
 }
 @Test void nativeTypedObjectsAreNotClassifiedAsIngressByName(){
  var sameName=Map.<String,Object>of("name","same-name");
  var rows=GatewayResourceDirectory.routeRows(List.of(sameName,Map.<String,Object>of("name","platform-probe-internal")),List.of(sameName),List.of(sameName));
  var types=new HashMap<String,Object>();
  rows.forEach(row->types.put(row.get("type").toString(),row.get("nativeKind")));
  assertEquals(3,rows.size());
  assertEquals(Map.of("HTTP","Ingress","MODEL","AiRoute","MCP","McpServer"),types);
 }
}
